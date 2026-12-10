import os

OUT_DIRS = [
    r"C:\dev\potret\luts",
    r"C:\dev\potret\app\src\main\assets\luts",
]
for d in OUT_DIRS:
    os.makedirs(d, exist_ok=True)

def clamp(x, lo=0.0, hi=1.0):
    return lo if x < lo else (hi if x > hi else x)

def s_curve(x, strength, pivot=0.5):
    if x <= 0.0:
        return 0.0
    if x >= 1.0:
        return 1.0
    if x < pivot:
        return pivot * ((x / pivot) ** strength)
    return 1.0 - (1.0 - pivot) * (((1.0 - x) / (1.0 - pivot)) ** strength)

def rolloff_highlights(x, threshold=0.72, softness=0.28):
    if x <= threshold:
        return x
    t = (x - threshold) / (1.0 - threshold)
    return threshold + (t / (1.0 + softness * t)) * (1.0 - threshold)

def rgb_to_luma(r, g, b):
    return 0.2126 * r + 0.7152 * g + 0.0722 * b

def apply_sat(r, g, b, sat):
    y = rgb_to_luma(r, g, b)
    return y + (r - y) * sat, y + (g - y) * sat, y + (b - y) * sat

def portra_400(r, g, b):
    r = rolloff_highlights(r, 0.70, 0.30)
    g = rolloff_highlights(g, 0.70, 0.30)
    b = rolloff_highlights(b, 0.70, 0.30)
    r = s_curve(r, 1.08, 0.48)
    g = s_curve(g, 1.08, 0.48)
    b = s_curve(b, 1.06, 0.48)
    lift = 0.026
    r = lift + r * (1.0 - lift)
    g = lift + g * (1.0 - lift)
    b = lift + b * (1.0 - lift)
    nr = r * 1.03 + g * 0.02 - b * 0.015
    ng = r * 0.01 + g * 0.99 + b * 0.01
    nb = -r * 0.015 + g * 0.025 + b * 0.955
    r, g, b = apply_sat(nr, ng, nb, 0.96)
    y = rgb_to_luma(r, g, b)
    sh = (1.0 - y) ** 2.0
    hi = y ** 1.8
    r += 0.008 * sh + 0.024 * hi
    g += 0.010 * sh + 0.014 * hi
    b += 0.014 * sh - 0.014 * hi
    return clamp(r), clamp(g), clamp(b)

def fuji_classic_chrome(r, g, b):
    r = rolloff_highlights(r, 0.74, 0.22)
    g = rolloff_highlights(g, 0.74, 0.22)
    b = rolloff_highlights(b, 0.74, 0.22)
    r = s_curve(r, 1.22, 0.50)
    g = s_curve(g, 1.22, 0.50)
    b = s_curve(b, 1.20, 0.50)
    nr = r * 1.02 + g * 0.015 - b * 0.025
    ng = r * 0.015 + g * 0.955 + b * 0.03
    nb = -r * 0.01 + g * 0.055 + b * 0.925
    r, g, b = apply_sat(nr, ng, nb, 0.84)
    y = rgb_to_luma(r, g, b)
    sh = (1.0 - y) ** 1.9
    hi = y ** 2.0
    r += -0.012 * sh + 0.018 * hi
    g += 0.002 * sh + 0.010 * hi
    b += 0.016 * sh - 0.010 * hi
    return clamp(r), clamp(g), clamp(b)

def vivo_zeiss_cine(r, g, b):
    r = rolloff_highlights(r, 0.68, 0.34)
    g = rolloff_highlights(g, 0.68, 0.34)
    b = rolloff_highlights(b, 0.68, 0.34)
    r = s_curve(r, 1.15, 0.49)
    g = s_curve(g, 1.15, 0.49)
    b = s_curve(b, 1.14, 0.49)
    lift = 0.022
    r = lift + r * (1.0 - lift)
    g = lift + g * (1.0 - lift)
    b = lift + b * (1.0 - lift)
    r, g, b = apply_sat(r, g, b, 1.06)
    y = rgb_to_luma(r, g, b)
    sh = (1.0 - y) ** 1.7
    hi = y ** 1.6
    r += -0.036 * sh + 0.040 * hi
    g += 0.012 * sh + 0.016 * hi
    b += 0.042 * sh - 0.030 * hi
    return clamp(r), clamp(g), clamp(b)

def leica_m_street(r, g, b):
    r = rolloff_highlights(r, 0.72, 0.24)
    g = rolloff_highlights(g, 0.72, 0.24)
    b = rolloff_highlights(b, 0.72, 0.24)
    r = s_curve(r, 1.26, 0.51)
    g = s_curve(g, 1.26, 0.51)
    b = s_curve(b, 1.24, 0.51)
    nr = r * 1.05 - g * 0.02 - b * 0.01
    ng = r * 0.005 + g * 0.985 + b * 0.01
    nb = -r * 0.01 + g * 0.015 + b * 0.98
    r, g, b = apply_sat(nr, ng, nb, 0.93)
    y = rgb_to_luma(r, g, b)
    sh = (1.0 - y) ** 2.2
    hi = y ** 1.9
    r += -0.010 * sh + 0.020 * hi
    g += -0.008 * sh + 0.010 * hi
    b += 0.006 * sh - 0.012 * hi
    return clamp(r), clamp(g), clamp(b)

def tokyo_night_neon(r, g, b):
    r = rolloff_highlights(r, 0.70, 0.26)
    g = rolloff_highlights(g, 0.70, 0.26)
    b = rolloff_highlights(b, 0.70, 0.26)
    r = s_curve(r, 1.18, 0.46)
    g = s_curve(g, 1.18, 0.46)
    b = s_curve(b, 1.16, 0.46)
    r, g, b = apply_sat(r, g, b, 1.12)
    y = rgb_to_luma(r, g, b)
    sh = (1.0 - y) ** 1.6
    hi = y ** 1.5
    r += -0.048 * sh + 0.046 * hi
    g += 0.004 * sh - 0.006 * hi
    b += 0.062 * sh + 0.010 * hi
    return clamp(r), clamp(g), clamp(b)

LUTS = [
    ("Potret_Kodak_Portra_400.cube", "Kodak Portra 400", portra_400),
    ("Potret_Fuji_Classic_Chrome.cube", "Fuji Classic Chrome", fuji_classic_chrome),
    ("Potret_Vivo_ZEISS_Cine.cube", "Vivo ZEISS Cine", vivo_zeiss_cine),
    ("Potret_Leica_M_Street.cube", "Leica M Street", leica_m_street),
    ("Potret_Tokyo_Night_Neon.cube", "Tokyo Night Neon", tokyo_night_neon),
]

SIZE = 17

for fname, title, fn in LUTS:
    lines = [
        "# Potret Starter LUT Pack (Rec.709 Creative 3D LUT)",
        f'TITLE "{title}"',
        f"LUT_3D_SIZE {SIZE}",
        "DOMAIN_MIN 0.0 0.0 0.0",
        "DOMAIN_MAX 1.0 1.0 1.0",
        "",
    ]
    denom = float(SIZE - 1)
    for bi in range(SIZE):
        b = bi / denom
        for gi in range(SIZE):
            g = gi / denom
            for ri in range(SIZE):
                r = ri / denom
                or_, og, ob = fn(r, g, b)
                lines.append(f"{or_:.6f} {og:.6f} {ob:.6f}")
    text = "\n".join(lines) + "\n"
    for d in OUT_DIRS:
        with open(os.path.join(d, fname), "w", encoding="utf-8") as f:
            f.write(text)
    print(f"Wrote {fname} ({SIZE}^3)")
