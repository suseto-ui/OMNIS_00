import asyncio
import logging
from typing import List, Optional, Tuple

from fastapi import APIRouter, WebSocket, WebSocketDisconnect
from sqlalchemy import select

import backend.database as db_module
from backend.config import is_production_env
from backend.models import User
from backend.security.auth_utils import decode_access_token
from backend.security.in_memory_store import fs_find_one
from backend.token_service import token_telemetry_service

router = APIRouter(prefix="/api/dashboard", tags=["Dashboard Metrics"])
logger = logging.getLogger("omnis.dashboard")


class ConnectionManager:
    def __init__(self):
        self.active_connections: List[WebSocket] = []
        self._broadcaster_task: Optional[asyncio.Task] = None

    async def connect(self, websocket: WebSocket, subprotocol: Optional[str] = None):
        if subprotocol:
            await websocket.accept(subprotocol=subprotocol)
        else:
            await websocket.accept()
        self.active_connections.append(websocket)
        if self._broadcaster_task is None or self._broadcaster_task.done():
            self._broadcaster_task = asyncio.create_task(metric_generator())

    def disconnect(self, websocket: WebSocket):
        if websocket in self.active_connections:
            self.active_connections.remove(websocket)

    async def broadcast(self, message: dict):
        stale: List[WebSocket] = []
        for connection in list(self.active_connections):
            try:
                await connection.send_json(message)
            except Exception:
                stale.append(connection)
        for conn in stale:
            self.disconnect(conn)


manager = ConnectionManager()


async def metric_generator():
    """Streamuje živé metriky pouze dokud jsou připojeni aktivní klienti."""
    while manager.active_connections:
        telemetry = token_telemetry_service.get_telemetry()
        metrics = {
            "token_usage": int(getattr(telemetry, "cumulative_total_tokens", 0)),
            "queries_executed": int(getattr(telemetry, "total_queries_executed", 0)),
            "active_ws_clients": len(manager.active_connections),
            "sync_status": "SYNCED",
        }
        await manager.broadcast(metrics)
        await asyncio.sleep(2)


def _extract_ws_token(websocket: WebSocket) -> Tuple[str, Optional[str]]:
    auth_header = (websocket.headers.get("authorization") or "").strip()
    if auth_header.startswith("Bearer "):
        return auth_header[7:].strip(), None

    raw_proto = (websocket.headers.get("sec-websocket-protocol") or "").strip()
    if raw_proto:
        parts = [p.strip() for p in raw_proto.split(",") if p.strip()]
        for proto in parts:
            if proto.lower().startswith("bearer.") and len(proto) > 7:
                return proto[7:].strip(), proto
        if len(parts) >= 2 and parts[0].lower() == "bearer":
            return parts[1], parts[0]

    if not is_production_env():
        return (websocket.query_params.get("token") or "").strip(), None
    return "", None


async def _is_ws_user_active_and_approved(username: str) -> bool:
    factory = db_module.async_session_factory
    is_mock_factory = factory is None or isinstance(factory, db_module._NullSessionFactory)
    if is_mock_factory:
        if is_production_env():
            return False
        fs_user = fs_find_one("users", username=username)
        if fs_user is None:
            return False
        return bool(fs_user.get("is_active", False)) and bool(fs_user.get("is_approved", False))

    try:
        async with factory() as session:
            result = await session.execute(select(User).where(User.username == username))
            user = result.scalar_one_or_none()
            if not user:
                return False
            return bool(user.is_active) and bool(user.is_approved)
    except Exception as exc:
        logger.warning("WebSocket user verification error: %s", exc)
        return False


@router.websocket("/ws/metrics")
async def websocket_endpoint(websocket: WebSocket):
    token, accepted_subprotocol = _extract_ws_token(websocket)
    payload = decode_access_token(token) if token else None
    username = payload.get("sub") if isinstance(payload, dict) else None
    if not username or not await _is_ws_user_active_and_approved(str(username)):
        await websocket.close(code=1008)
        return

    await manager.connect(websocket, subprotocol=accepted_subprotocol)
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        manager.disconnect(websocket)
