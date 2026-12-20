"""Exact integer-frame timeline utilities; core uses only the Python standard library."""
from fractions import Fraction
from dataclasses import dataclass

@dataclass(frozen=True)
class Timeline:
    duration_seconds: Fraction
    fps: int = 24
    def __post_init__(self):
        if self.duration_seconds <= 0 or self.fps <= 0:
            raise ValueError("duration and fps must be positive")
    @property
    def frame_count(self) -> int:
        frames = self.duration_seconds * self.fps
        if frames.denominator != 1:
            raise ValueError("duration must resolve to an integer frame count")
        return frames.numerator
    def timestamp(self, frame: int) -> Fraction:
        if frame < 0 or frame >= self.frame_count:
            raise IndexError(frame)
        return Fraction(frame, self.fps)
    def frame_at(self, seconds: Fraction) -> int:
        return min(self.frame_count - 1, max(0, int(seconds * self.fps)))

def scene_ranges(durations, fps=24):
    """Return exact half-open frame ranges; reject fractional-frame boundaries."""
    result, cursor = [], 0
    for duration in durations:
        frames = Fraction(str(duration)) * fps
        if frames.denominator != 1 or frames <= 0:
            raise ValueError("scene duration must be positive and frame-aligned")
        result.append((cursor, cursor + frames.numerator)); cursor += frames.numerator
    return result
