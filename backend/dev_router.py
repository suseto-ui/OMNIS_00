"""Compatibility re-export shim pointing to the canonical mounted router in backend/dev.py."""

from backend.dev import (
    DevFeedbackRequest,
    dev_router,
    get_telemetry,
    get_token_telemetry,
    log_feedback,
    reset_telemetry,
    reset_token_telemetry,
    router,
    track_token_usage,
)

__all__ = [
    "DevFeedbackRequest",
    "dev_router",
    "get_telemetry",
    "get_token_telemetry",
    "log_feedback",
    "reset_telemetry",
    "reset_token_telemetry",
    "router",
    "track_token_usage",
]
