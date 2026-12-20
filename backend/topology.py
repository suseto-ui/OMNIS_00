import math
from typing import Dict


def calculate_euler_characteristic(v: int, e: int, f: int) -> int:
    """Eulerova charakteristika komplexu: χ = V − E + F = β₀ − β₁ + β₂."""
    return int(v) - int(e) + int(f)


def calculate_betti_numbers(v: int, e: int, f: int = 0) -> Dict[str, int]:
    """
    Výpočet Bettových čísel pro souvislý kognitivní graf:
    β₀ = 1 (počet souvislých komponent),
    β₂ = max(0, f) (počet uzavřených 2D dutin/ploch),
    β₁ = max(0, β₀ + β₂ − χ) tak, aby striktně platilo χ = β₀ − β₁ + β₂.
    Pro 1D graf (f = 0, β₀ = 1, β₂ = 0) s β₁ = 5 platí χ = 1 − 5 + 0 = −4.
    """
    beta0 = 1 if v > 0 else 0
    beta2 = max(0, int(f))
    chi = calculate_euler_characteristic(v, e, beta2)
    beta1 = max(0, beta0 + beta2 - chi)
    chi_checked = beta0 - beta1 + beta2
    return {
        "beta0": beta0,
        "beta1": beta1,
        "beta2": beta2,
        "euler_chi": chi_checked,
    }


def calculate_entropy(probabilities: list[float]) -> float:
    """Systémová informační entropie S = -sum(p_i * ln(p_i))."""
    return -sum(p * math.log(p) for p in probabilities if p > 0)
