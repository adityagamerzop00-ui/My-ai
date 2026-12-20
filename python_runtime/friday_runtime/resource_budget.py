"""Conservative host/device-independent budgeting policy; caller supplies measured conditions."""
from dataclasses import dataclass

@dataclass(frozen=True)
class RuntimeConditions:
    available_memory_mb: int
    free_storage_mb: int
    thermal_severity: int = 0
    battery_percent: int = 100
    charging: bool = False
    memory_pressure: bool = False

@dataclass(frozen=True)
class RenderBudget:
    max_working_memory_mb: int
    active_layer_batch: int
    workers: int
    preview_scale: float
    may_start_heavy_job: bool
    pause_reason: str | None = None

def calculate_budget(state: RuntimeConditions, preferred_mb=1200, charging_only=False):
    if min(state.available_memory_mb,state.free_storage_mb,state.battery_percent)<0: raise ValueError("runtime metrics cannot be negative")
    reason=None
    if state.thermal_severity>=4: reason="severe thermal pressure"
    elif state.memory_pressure or state.available_memory_mb<256: reason="memory pressure"
    elif state.free_storage_mb<256: reason="insufficient storage"
    elif state.battery_percent<=20 and not state.charging: reason="low battery"
    elif charging_only and not state.charging: reason="charging-only policy"
    cap=max(128,min(preferred_mb,int(state.available_memory_mb*.28)))
    constrained=reason is not None or state.thermal_severity>=2 or state.battery_percent<=30
    return RenderBudget(cap,1 if constrained else 3,1,0.5 if constrained else 1.0,reason is None,reason)
