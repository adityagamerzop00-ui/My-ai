"""Deterministic keyframe animation math shared by portable rendering adapters."""
from dataclasses import dataclass
from math import floor

EASING = {
    "linear": lambda t: t,
    "ease_in": lambda t: t*t,
    "ease_out": lambda t: 1-(1-t)*(1-t),
    "ease_in_out": lambda t: 2*t*t if t < .5 else 1-((-2*t+2)**2)/2,
    "smoothstep": lambda t: t*t*(3-2*t),
}

def lerp(a, b, t): return a + (b-a)*t

def sample_keyframes(keyframes, time, easing="linear", loop=False):
    if not keyframes: raise ValueError("at least one keyframe required")
    points = sorted((float(t), float(v)) for t, v in keyframes)
    if any(points[i][0] >= points[i+1][0] for i in range(len(points)-1)):
        raise ValueError("keyframe times must be unique")
    if easing not in EASING: raise ValueError(f"unsupported easing: {easing}")
    start, end = points[0][0], points[-1][0]
    if loop and end > start: time = start + ((time-start) % (end-start))
    if time <= start: return points[0][1]
    if time >= end: return points[-1][1]
    for (ta, va), (tb, vb) in zip(points, points[1:]):
        if ta <= time <= tb:
            fraction = EASING[easing]((time-ta)/(tb-ta))
            return lerp(va, vb, fraction)
    return points[-1][1]

def sample_path(points, time, duration, easing="linear", loop=False):
    if duration <= 0 or not points: raise ValueError("path and positive duration required")
    if len(points) == 1: return tuple(points[0])
    local = time % duration if loop else min(max(time, 0), duration)
    scaled = local / duration * (len(points)-1)
    index = min(floor(scaled), len(points)-2)
    frac = EASING[easing](scaled-index)
    return tuple(lerp(a, b, frac) for a, b in zip(points[index], points[index+1]))

def character_pose(action, t, duration=1.0):
    """Return normalized body pose channels for simple transforms/animation."""
    phase = (t / max(duration, 1e-9)) * 6.283185307179586
    if action == "idle": return {"bob": .025 * __import__("math").sin(phase), "leg": 0.0}
    if action == "walk": return {"bob": .04 * abs(__import__("math").sin(phase)), "leg": .55 * __import__("math").sin(phase)}
    if action == "run": return {"bob": .08 * abs(__import__("math").sin(phase)), "leg": .9 * __import__("math").sin(phase)}
    if action == "jump":
        u = min(max(t / max(duration, 1e-9), 0), 1)
        return {"bob": 4*u*(1-u), "leg": 0.0}
    if action == "blink": return {"eye_scale": .1 if abs((t % 3.0)-1.5) < .12 else 1.0}
    if action == "talk": return {"mouth": .5 + .5*__import__("math").sin(phase*3)}
    if action == "turn": return {"rotation": sample_keyframes([(0, 0), (duration, 180)], t)}
    if action in {"look_around", "happy", "sad", "surprised", "idle"}: return {"expression": action}
    raise ValueError(f"unsupported action: {action}")
