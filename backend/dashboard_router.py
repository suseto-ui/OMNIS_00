from fastapi import APIRouter, WebSocket, WebSocketDisconnect
import asyncio
import logging
from typing import List, Optional

from backend.security.auth_utils import decode_access_token
from backend.token_service import token_telemetry_service

router = APIRouter(prefix="/api/dashboard", tags=["Dashboard Metrics"])
logger = logging.getLogger("omnis.dashboard")


class ConnectionManager:
    def __init__(self):
        self.active_connections: List[WebSocket] = []
        self._broadcaster_task: Optional[asyncio.Task] = None

    async def connect(self, websocket: WebSocket):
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


def _extract_ws_token(websocket: WebSocket) -> str:
    auth_header = (websocket.headers.get("authorization") or "").strip()
    if auth_header.startswith("Bearer "):
        return auth_header[7:].strip()
    return (websocket.query_params.get("token") or "").strip()


@router.websocket("/ws/metrics")
async def websocket_endpoint(websocket: WebSocket):
    token = _extract_ws_token(websocket)
    payload = decode_access_token(token) if token else None
    if not payload or not payload.get("sub"):
        await websocket.close(code=1008)
        return

    await manager.connect(websocket)
    try:
        while True:
            await websocket.receive_text()
    except WebSocketDisconnect:
        manager.disconnect(websocket)
