"""Shadowing — §Phase 8C."""

from __future__ import annotations

from typing import Literal

from pydantic import Field, model_validator

from .common import StrictModel
from .enums import Accent, CEFRLevel, ReviewStatus

__all__ = ["ShadowingSegment", "ShadowingClip"]


class ShadowingSegment(StrictModel):
    order: int = Field(ge=1)
    text: str = Field(min_length=3)
    start_ms: int | None = Field(default=None, ge=0)
    end_ms: int | None = Field(default=None, ge=0)
    # Nghĩa tiếng Việt của câu, hiện cho người học sau khi kiểm tra đáp án.
    translation_vi: str | None = Field(default=None, min_length=1)


# Chủ đề mà thư viện nghe chép lọc theo (DictationImport.TOPICS ở backend).
ShadowingTopic = Literal["Daily Conversation", "Travel", "Work", "IELTS", "TOEIC", "News", "Academic English"]


class ShadowingClip(StrictModel):
    """§Phase 8C — 20–30 đoạn 30–60 giây, có timestamp từng câu."""
    clip_id: str = Field(min_length=1)
    # Tên tình huống ("Ở hiệu thuốc") - đặt bối cảnh, không lộ câu nào trong bài.
    title: str | None = Field(default=None, min_length=3, max_length=200)
    topic: ShadowingTopic | None = None
    cefr_level: CEFRLevel
    accent: Accent
    script: str = Field(min_length=20)
    audio_url: str | None = None            # null cho tới khi TTS xong
    duration_ms: int | None = Field(default=None, ge=0)
    segments: list[ShadowingSegment] = Field(min_length=1)
    concept_ids: list[str] = Field(min_length=1)
    practice_modes: list[Literal["shadowing", "dictation"]] = Field(
        default_factory=lambda: ["shadowing", "dictation"], min_length=1)
    review_status: ReviewStatus = ReviewStatus.DRAFT

    @model_validator(mode="after")
    def segment_order_contiguous(self):
        orders = [s.order for s in self.segments]
        if orders != list(range(1, len(orders) + 1)):
            raise ValueError(f"segment.order phải liên tục từ 1, đang là {orders}")
        return self

    @model_validator(mode="after")
    def duration_in_range(self):
        """30–60 giây theo §Phase 8C. Chỉ kiểm khi đã có audio thật."""
        if self.duration_ms is not None and not (20_000 <= self.duration_ms <= 90_000):
            raise ValueError(
                f"duration_ms={self.duration_ms} ngoài khoảng hợp lý 20–90 giây")
        return self
