"""IDM core: an adaptive, resumable download engine (reference implementation)."""

from .controller import AdaptiveController, ControllerConfig
from .engine import Downloader, Progress, Result

__all__ = ["AdaptiveController", "ControllerConfig", "Downloader", "Progress", "Result"]
__version__ = "0.1.0"
