"""
Synthetic FHIR R4 EHR data generator for a cohort of patients with either diabetic retinopathy or aortic stenosis
(cohorts 'diabetic_retinopathy', 'aortic_stenosis' and 'dr_as_mixed' of synthetic_ehr.py).

Builds FHIR R4 resources per https://hl7.org/fhir/ :
  * Patient     (with managingOrganization per site)
  * Condition   (primary diagnosis graded by severity + comorbidities, ICD-10 + SNOMED CT codings)
  * Observation (vitals, labs, smoking status, and retinal / echocardiography markers -> LOINC codings;
                 disease-specific markers track the severity grade)

Supports site profiles (london, north-west) with site-level case-mix differences, and writes the typed parquet
tables patients.parq, conditions.parq, observations.parq.
"""

from __future__ import annotations

import random
from datetime import datetime, timedelta, timezone
from pathlib import Path

from synthetic_ehr_common import (
    COMMON_OBSERVATIONS,
    ICD10,
    LOINC_SMOKING,
    SMOKING_SNOMED,
    SNOMED,
    _bundle,
    _coding,
    build_coded_observation,
    build_condition,
    build_patient,
    build_quantity_observation,
    flatten_observation,
    random_datetime_between,
    write_table,
)

COMORBIDITIES = {
    "type2_diabetes": {
        "snomed": ("44054006", "Type 2 diabetes mellitus"),
        "icd10": ("E11.9", "Type 2 diabetes mellitus without complications"),
    },
    "hypertension": {
        "snomed": ("38341003", "Hypertensive disorder"),
        "icd10": ("I10", "Essential (primary) hypertension"),
    },
}

# ---------------------------------------------------------------------------
# Site configuration and cohort definitions
# ---------------------------------------------------------------------------

# Each site differs in cohort mix (dr_prevalence), smoking prevalence and
# severity distribution, mirroring SITES in synthetic_ehr_nsclc.py.
SITES = {
    "default": {
        "display": "default",
        "dr_prevalence": 0.50,
        "never_smoker_prev": 0.45,
        "dr_grade_weights": [0.40, 0.30, 0.15, 0.15],
        "as_grade_weights": [0.35, 0.35, 0.30],
    },
    "london": {
        "display": "London",
        "dr_prevalence": 0.56,
        "never_smoker_prev": 0.50,
        "dr_grade_weights": [0.42, 0.30, 0.16, 0.12],
        "as_grade_weights": [0.38, 0.35, 0.27],
    },
    "north-west": {
        "display": "The North West",
        "dr_prevalence": 0.48,
        "never_smoker_prev": 0.38,
        "dr_grade_weights": [0.32, 0.30, 0.20, 0.18],
        "as_grade_weights": [0.28, 0.36, 0.36],
    }
}

COHORTS = {
    "diabetic_retinopathy": {
        "birth_years": (1945, 1985),
        "icd10": ("E11.3", "Type 2 diabetes mellitus with ophthalmic complications"),
        "grade_weights_key": "dr_grade_weights",
        # (label, severity, snomed) - ordered mildest to most severe.
        "grades": [
            ("Mild NPDR", "mild", ("312903003", "Mild nonproliferative retinopathy due to diabetes mellitus")),
            ("Moderate NPDR", "moderate", ("312904009", "Moderate nonproliferative retinopathy due to diabetes mellitus")),
            ("Severe NPDR", "severe", ("312905005", "Severe nonproliferative retinopathy due to diabetes mellitus")),
            ("PDR", "severe", ("59276001", "Proliferative retinopathy due to diabetes mellitus")),
        ],
        # (comorbidity, probability, years before diagnosis (min, max))
        "comorbidities": [("type2_diabetes", 1.0, (3, 20)), ("hypertension", 0.5, (1, 15))],
        # (loinc, display, unit, (low, high) at mildest, (low, high) at most severe, category, decimals)
        "markers": [
            ("4548-4", "Hemoglobin A1c/Hemoglobin.total in Blood", "%", (6.5, 8.0), (8.5, 12.0), "laboratory", 1),
            ("2345-7", "Glucose [Mass/volume] in Serum or Plasma", "mg/dL", (110, 180), (160, 320), "laboratory", 0),
            (
                "62238-1",
                "Glomerular filtration rate [Volume Rate/Area] in Serum, Plasma or Blood by Creatinine-based formula (CKD-EPI)/1.73 sq M",
                "mL/min/{1.73_m2}",
                (70, 100),
                (30, 70),
                "laboratory",
                0,
            ),
            ("9318-7", "Albumin/Creatinine [Mass Ratio] in Urine", "mg/g", (5, 40), (30, 300), "laboratory", 0),
            ("79876-9", "Visual acuity best corrected Right eye by ETDRS eye chart", "{score}", (75, 90), (35, 75), "exam", 0),
            ("79877-7", "Visual acuity best corrected Left eye by ETDRS eye chart", "{score}", (75, 90), (35, 75), "exam", 0),
        ],
    },
    "aortic_stenosis": {
        "birth_years": (1932, 1965),
        "icd10": ("I35.0", "Aortic (valve) stenosis"),
        "grade_weights_key": "as_grade_weights",
        "grades": [
            ("Mild AS", "mild", ("60573004", "Aortic valve stenosis")),
            ("Moderate AS", "moderate", ("60573004", "Aortic valve stenosis")),
            ("Severe AS", "severe", ("60573004", "Aortic valve stenosis")),
        ],
        "comorbidities": [("hypertension", 0.6, (1, 20)), ("type2_diabetes", 0.25, (1, 20))],
        "markers": [
            ("79964-3", "Aortic valve Maximum blood flow velocity during systole by US.doppler", "m/s", (2.6, 2.9), (4.0, 5.5), "imaging", 1),
            (
                "79962-7",
                "Aortic valve Mean systole pressure gradient by US.doppler+Calculated by simplified Bernoulli",
                "mm[Hg]",
                (10, 20),
                (40, 70),
                "imaging",
                0,
            ),
            ("18089-3", "Aortic valve Orifice area by US", "cm2", (1.5, 2.0), (0.6, 1.0), "imaging", 2),
            ("18043-0", "Left ventricular Ejection fraction by US", "%", (55, 70), (30, 60), "imaging", 0),
            (
                "33762-6",
                "Natriuretic peptide.B prohormone N-Terminal [Mass/volume] in Serum or Plasma",
                "pg/mL",
                (100, 400),
                (600, 4000),
                "laboratory",
                0,
            ),
        ],
    },
}

def build_marker_observation(
    patient_id: str, marker: tuple, grade_fraction: float, effective: datetime
) -> dict:
    """Quantity Observation whose value range is interpolated between mildest and most severe grade."""
    loinc, display, unit, (lo_mild, hi_mild), (lo_severe, hi_severe), category, decimals = marker
    low = lo_mild + (lo_severe - lo_mild) * grade_fraction
    high = hi_mild + (hi_severe - hi_mild) * grade_fraction
    return build_quantity_observation(
        patient_id, loinc, display, unit, low, high, effective, category, decimals=decimals
    )


# ---------------------------------------------------------------------------
# Patient record assembly


# ---------------------------------------------------------------------------
# Patient record assembly
# ---------------------------------------------------------------------------

def _encounter_observations(
    pid: str, effective: datetime, cohort: str, grade_fraction: float
) -> list[dict]:
    """Random vitals/labs plus disease-specific markers for one encounter."""
    out: list[dict] = []
    sampled = random.sample(COMMON_OBSERVATIONS, k=random.randint(4, 7))
    for loinc, display, unit, low, high, category in sampled:
        out.append(build_quantity_observation(pid, loinc, display, unit, low, high, effective, category))
    for marker in COHORTS[cohort]["markers"]:
        out.append(build_marker_observation(pid, marker, grade_fraction, effective))
    return out


def generate_patient_record(cohort: str, site: str = "default") -> dict:
    """Return a FHIR Bundle (collection) for one synthetic DR or AS patient."""
    cfg = SITES[site]
    spec = COHORTS[cohort]
    patient = build_patient(site, SITES[site].get("display", site), COHORTS[cohort]["birth_years"])
    pid = patient["id"]

    now = datetime.now(timezone.utc).replace(tzinfo=None)
    diagnosis = random_datetime_between(now - timedelta(days=3 * 365), now - timedelta(days=90))

    grades = spec["grades"]
    grade_index = random.choices(range(len(grades)), weights=cfg[spec["grade_weights_key"]])[0]
    _, severity, snomed = grades[grade_index]
    grade_fraction = grade_index / (len(grades) - 1)

    resources: list[dict] = [
        patient,
        build_condition(pid, snomed, spec["icd10"], diagnosis, "encounter-diagnosis", severity),
    ]

    for name, probability, (min_years, max_years) in spec["comorbidities"]:
        if random.random() < probability:
            onset = diagnosis - timedelta(days=random.randint(min_years * 365, max_years * 365))
            comorbidity = COMORBIDITIES[name]
            resources.append(
                build_condition(pid, comorbidity["snomed"], comorbidity["icd10"], onset, "problem-list-item")
            )

    # Baseline encounter: smoking status + vitals/labs + disease-specific markers.
    baseline = diagnosis + timedelta(days=random.randint(1, 10))
    r = random.random()
    if r < cfg["never_smoker_prev"]:
        smoking = "never"
    elif r < cfg["never_smoker_prev"] + 0.35:
        smoking = "former"
    else:
        smoking = "current"
    smk_code, smk_text = SMOKING_SNOMED[smoking]
    resources.append(
        build_coded_observation(pid, *LOINC_SMOKING, baseline, SNOMED, smk_code, smk_text, category="social-history")
    )
    resources.extend(_encounter_observations(pid, baseline, cohort, grade_fraction))

    # Follow-up encounters (1-3 visits after baseline).
    for _ in range(random.randint(1, 3)):
        effective = random_datetime_between(baseline, now)
        resources.extend(_encounter_observations(pid, effective, cohort, grade_fraction))

    return _bundle(resources)


# ---------------------------------------------------------------------------
# Flattening FHIR resources into typed parquet tables


# ---------------------------------------------------------------------------
# Flattening FHIR resources into typed parquet tables
# ---------------------------------------------------------------------------

def flatten_patient(r: dict, cohort: str) -> dict:
    name = r["name"][0]
    return {
        "patient_id": r["id"],
        "mrn": r["identifier"][0]["value"],
        "family_name": name["family"],
        "given_name": name["given"][0],
        "gender": r["gender"],
        "birth_date": r["birthDate"],
        "deceased_datetime": r.get("deceasedDateTime", ""),
        "managing_organization": r.get("managingOrganization", {}).get("display", ""),
        "cohort": cohort,
    }


def flatten_condition(r: dict) -> dict:
    snomed_code, snomed_display = _coding(r["code"], SNOMED)
    icd_code, _ = _coding(r["code"], ICD10)
    return {
        "condition_id": r["id"],
        "patient_id": r["subject"]["reference"].split("/")[1],
        "snomed_code": snomed_code,
        "icd10_code": icd_code,
        "description": snomed_display,
        "category": r["category"][0]["coding"][0]["code"],
        "clinical_status": r["clinicalStatus"]["coding"][0]["code"],
        "verification_status": r["verificationStatus"]["coding"][0]["code"],
        "severity": r["severity"]["coding"][0]["display"] if "severity" in r else "",
        "onset_datetime": r["onsetDateTime"],
        "recorded_date": r["recordedDate"],
    }


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def run(patients: int, site: str, output: Path, cohort: str = "dr_as_mixed") -> None:
    """Generates the tables of the cohort (a cohort name, or 'dr_as_mixed') in the output directory."""
    output.mkdir(parents=True, exist_ok=True)

    dr_prev = SITES[site]["dr_prevalence"]
    patient_rows, conditions, observations = [], [], []

    for _ in range(patients):
        if cohort == "dr_as_mixed":
            patient_cohort = "diabetic_retinopathy" if random.random() < dr_prev else "aortic_stenosis"
        else:
            patient_cohort = cohort
        bundle = generate_patient_record(patient_cohort, site)
        for entry in bundle["entry"]:
            r = entry["resource"]
            rt = r["resourceType"]
            if rt == "Patient":
                patient_rows.append(flatten_patient(r, patient_cohort))
            elif rt == "Condition":
                conditions.append(flatten_condition(r))
            elif rt == "Observation":
                observations.append(flatten_observation(r))

    write_table(output / "patients.parq", patient_rows)
    write_table(output / "conditions.parq", conditions)
    write_table(output / "observations.parq", observations)
