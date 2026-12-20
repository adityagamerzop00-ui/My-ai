"""Original, parameterized 2D procedural animal geometry; no external asset files."""
from dataclasses import dataclass
import hashlib, json

@dataclass(frozen=True)
class AnimalSpec:
    species: str
    body: tuple
    belly: tuple
    head: tuple
    ears: tuple
    tail: tuple
    scale: float = 1.0

PALETTES = {
    "fox": AnimalSpec("fox", (227,112,43), (255,205,126), (241,139,55), (237,133,51), (216,91,34)),
    "rabbit": AnimalSpec("rabbit", (205,185,174), (246,228,216), (220,199,189), (205,177,172), (233,217,210)),
    "bear": AnimalSpec("bear", (126,79,50), (203,157,112), (145,94,62), (119,73,48), (126,79,50)),
    "bird": AnimalSpec("bird", (74,151,200), (249,202,70), (88,170,210), (74,151,200), (49,118,173)),
    "turtle": AnimalSpec("turtle", (87,157,91), (128,188,97), (103,173,100), (85,151,82), (73,126,77)),
}

def character_spec(species, scale=1.0):
    try: spec = PALETTES[species.lower()]
    except KeyError as exc: raise ValueError(f"unsupported procedural animal: {species}") from exc
    return AnimalSpec(spec.species, spec.body, spec.belly, spec.head, spec.ears, spec.tail, float(scale))

def asset_hash(spec):
    return hashlib.sha256(json.dumps(spec.__dict__, sort_keys=True).encode()).hexdigest()
