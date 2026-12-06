"""AI-written IELTS Academic full test sets, offline.

The rules, prompts, builder, chart and step catalogue live in the AI service's source tree
(ai_service/app/generation/ielts); the admin "generate" button that used them is gone, and the
service no longer serves them. This package re-exports them for the command-line generator; only
the topic registry file (`topics`) and the direct model client (`llm`) are the pipeline's own.
"""

import sys
from pathlib import Path

_AI_SERVICE = Path(__file__).resolve().parents[2] / "ai_service"
if str(_AI_SERVICE) not in sys.path:
    sys.path.insert(0, str(_AI_SERVICE))

from app.generation.ielts import build, chart, prompts, rules, steps  # noqa: E402

__all__ = ["build", "chart", "prompts", "rules", "steps"]
