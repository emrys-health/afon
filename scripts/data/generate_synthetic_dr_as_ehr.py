"""
Synthetic FHIR R4 EHR data generator for a cohort of patients with either
diabetic retinopathy or aortic stenosis.

Follows the approach of scripts/data/generate_synthetic_ehr.py:
  - Builds FHIR R4 resources per https://hl7.org/fhir/ :
      * Patient     (with managingOrganization per site)
      * Condition   (primary diagnosis graded by severity + comorbidities,
                     ICD-10 + SNOMED CT codings)
      * Observation (vitals, labs, smoking status, and retinal /
                     echocardiography markers -> LOINC codings; disease-specific
                     markers track the severity grade)
  - Supports site profiles (--site) with site-level case-mix differences.
  - Writes typed parquet tables via fastparquet:
      patients.parq, conditions.parq, observations.parq

Usage (in the common afon python env):
    source $AFON_ROOT/scripts/python/python-source.sh
    python scripts/data/generate_synthetic_dr_as_ehr.py --patients 800 --site emrys --seed 1 --output target/emrys
"""

from __future__ import annotations

import argparse
import random
import uuid
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

import fastparquet as fp
import pandas as pd

# ---------------------------------------------------------------------------
# Reference terminology
# ---------------------------------------------------------------------------

SNOMED = "http://snomed.info/sct"
ICD10 = "http://hl7.org/fhir/sid/icd-10"
LOINC = "http://loinc.org"
UCUM = "http://unitsofmeasure.org"

LOINC_SMOKING = ("72166-2", "Tobacco smoking status")
SMOKING_SNOMED = {
    "never": ("266919005", "Never smoked tobacco"),
    "former": ("8517006", "Ex-smoker"),
    "current": ("77176002", "Smoker"),
}

SEVERITY_SNOMED = {
    "mild": ("255604002", "Mild"),
    "moderate": ("6736007", "Moderate severity"),
    "severe": ("24484000", "Severe"),
}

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
# severity distribution, mirroring SITES in generate_synthetic_ehr.py.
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
    },
    "emrys": {
        "dr_prevalence": 0.55,
        "never_smoker_prev": 0.42,
        "dr_grade_weights": [0.35, 0.32, 0.18, 0.15],
        "as_grade_weights": [0.30, 0.38, 0.32],
    },
    "wessex": {
        "dr_prevalence": 0.45,
        "never_smoker_prev": 0.48,
        "dr_grade_weights": [0.45, 0.30, 0.15, 0.10],
        "as_grade_weights": [0.40, 0.35, 0.25],
    },
    "tvs": {
        "dr_prevalence": 0.52,
        "never_smoker_prev": 0.52,
        "dr_grade_weights": [0.42, 0.30, 0.16, 0.12],
        "as_grade_weights": [0.38, 0.34, 0.28],
    },
    "westmids": {
        "dr_prevalence": 0.58,
        "never_smoker_prev": 0.38,
        "dr_grade_weights": [0.32, 0.30, 0.20, 0.18],
        "as_grade_weights": [0.28, 0.36, 0.36],
    },
    "eastern": {
        "dr_prevalence": 0.48,
        "never_smoker_prev": 0.44,
        "dr_grade_weights": [0.38, 0.30, 0.17, 0.15],
        "as_grade_weights": [0.33, 0.35, 0.32],
    },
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

# Common vital-sign / lab Observations applicable to all patients.
COMMON_OBSERVATIONS = [
    # (loinc, display, unit, low, high, category)
    ("8302-2", "Body height", "cm", 150.0, 195.0, "vital-signs"),
    ("29463-7", "Body weight", "kg", 48.0, 110.0, "vital-signs"),
    ("8867-4", "Heart rate", "/min", 55.0, 105.0, "vital-signs"),
    ("8480-6", "Systolic blood pressure", "mm[Hg]", 95.0, 165.0, "vital-signs"),
    ("8462-4", "Diastolic blood pressure", "mm[Hg]", 55.0, 100.0, "vital-signs"),
    ("718-7", "Hemoglobin [Mass/volume] in Blood", "g/dL", 8.5, 16.5, "laboratory"),
    ("6690-2", "Leukocytes [#/volume] in Blood by Automated count", "10*3/uL", 2.5, 12.0, "laboratory"),
    ("777-3", "Platelets [#/volume] in Blood by Automated count", "10*3/uL", 90.0, 420.0, "laboratory"),
    ("2160-0", "Creatinine [Mass/volume] in Serum or Plasma", "mg/dL", 0.5, 1.6, "laboratory"),
    ("1751-7", "Albumin [Mass/volume] in Serum or Plasma", "g/dL", 2.8, 5.0, "laboratory"),
]

FIRST_NAMES = {
    "male": ["James", "Oliver", "Noah", "Arthur", "George", "Leo", "Mohammed", "Harry", "Daniel", "Ethan"],
    "female": ["Olivia", "Amelia", "Isla", "Ava", "Freya", "Grace", "Sofia", "Emily", "Aisha", "Chloe"],
}
LAST_NAMES = [
    "Smith", "Jones", "Taylor", "Brown", "Williams", "Wilson", "Johnson",
    "Davies", "Patel", "Robinson", "Wright", "Khan", "Lewis", "Walker", "Hall",
]


# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def new_id() -> str:
    return str(uuid.uuid4())


def iso(dt: datetime) -> str:
    return dt.replace(microsecond=0, tzinfo=timezone.utc).isoformat()


def codeable_concept(system: str, code: str, display: str) -> dict:
    return {"coding": [{"system": system, "code": code, "display": display}], "text": display}


def random_datetime_between(start: datetime, end: datetime) -> datetime:
    delta = end - start
    return start + timedelta(seconds=random.randint(0, int(delta.total_seconds())))


# ---------------------------------------------------------------------------
# Resource builders
# ---------------------------------------------------------------------------

def build_patient(cohort: str, site: str = "default") -> dict:
    gender = random.choice(["male", "female"])
    first = random.choice(FIRST_NAMES[gender])
    last = random.choice(LAST_NAMES)
    birth_year = random.randint(*COHORTS[cohort]["birth_years"])
    birth = date(birth_year, random.randint(1, 12), random.randint(1, 28))
    return {
        "resourceType": "Patient",
        "id": new_id(),
        "meta": {"profile": ["http://hl7.org/fhir/StructureDefinition/Patient"]},
        "identifier": [
            {
                "system": "urn:synthetic:mrn",
                "value": f"MRN-{random.randint(100000, 999999)}",
            }
        ],
        "active": True,
        "name": [{"use": "official", "family": last, "given": [first]}],
        "gender": gender,
        "birthDate": birth.isoformat(),
        "managingOrganization": {
            "reference": f"Organization/{site}",
            "display": SITES[site].get("display", site),
        },
    }


def build_condition(
    patient_id: str,
    snomed: tuple[str, str],
    icd10: tuple[str, str],
    onset: datetime,
    category: str,
    severity: str | None = None,
) -> dict:
    snomed_code, snomed_display = snomed
    icd_code, icd_display = icd10
    condition = {
        "resourceType": "Condition",
        "id": new_id(),
        "meta": {"profile": ["http://hl7.org/fhir/StructureDefinition/Condition"]},
        "clinicalStatus": {
            "coding": [
                {
                    "system": "http://terminology.hl7.org/CodeSystem/condition-clinical",
                    "code": "active",
                    "display": "Active",
                }
            ]
        },
        "verificationStatus": {
            "coding": [
                {
                    "system": "http://terminology.hl7.org/CodeSystem/condition-ver-status",
                    "code": "confirmed",
                    "display": "Confirmed",
                }
            ]
        },
        "category": [
            {
                "coding": [
                    {
                        "system": "http://terminology.hl7.org/CodeSystem/condition-category",
                        "code": category,
                        "display": "Encounter Diagnosis" if category == "encounter-diagnosis" else "Problem List Item",
                    }
                ]
            }
        ],
        "code": {
            "coding": [
                {"system": SNOMED, "code": snomed_code, "display": snomed_display},
                {"system": ICD10, "code": icd_code, "display": icd_display},
            ],
            "text": snomed_display,
        },
        "subject": {"reference": f"Patient/{patient_id}"},
        "onsetDateTime": iso(onset),
        "recordedDate": iso(onset + timedelta(days=random.randint(1, 14))),
    }
    if severity is not None:
        condition["severity"] = codeable_concept(SNOMED, *SEVERITY_SNOMED[severity])
    return condition


def build_quantity_observation(
    patient_id: str,
    loinc: str,
    display: str,
    unit: str,
    low: float,
    high: float,
    effective: datetime,
    category: str = "laboratory",
    value: float | None = None,
    decimals: int = 1,
) -> dict:
    if value is None:
        value = round(random.uniform(low, high), decimals)
    return {
        "resourceType": "Observation",
        "id": new_id(),
        "meta": {"profile": ["http://hl7.org/fhir/StructureDefinition/Observation"]},
        "status": "final",
        "category": [
            {
                "coding": [
                    {
                        "system": "http://terminology.hl7.org/CodeSystem/observation-category",
                        "code": category,
                        "display": category.replace("-", " ").title(),
                    }
                ]
            }
        ],
        "code": codeable_concept(LOINC, loinc, display),
        "subject": {"reference": f"Patient/{patient_id}"},
        "effectiveDateTime": iso(effective),
        "valueQuantity": {"value": value, "unit": unit, "system": UCUM, "code": unit},
    }


def build_coded_observation(
    patient_id: str,
    loinc: str,
    display: str,
    effective: datetime,
    value_system: str,
    value_code: str,
    value_text: str,
    category: str = "laboratory",
) -> dict:
    return {
        "resourceType": "Observation",
        "id": new_id(),
        "meta": {"profile": ["http://hl7.org/fhir/StructureDefinition/Observation"]},
        "status": "final",
        "category": [
            {
                "coding": [
                    {
                        "system": "http://terminology.hl7.org/CodeSystem/observation-category",
                        "code": category,
                        "display": category.replace("-", " ").title(),
                    }
                ]
            }
        ],
        "code": codeable_concept(LOINC, loinc, display),
        "subject": {"reference": f"Patient/{patient_id}"},
        "effectiveDateTime": iso(effective),
        "valueCodeableConcept": codeable_concept(value_system, value_code, value_text),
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

def _bundle(resources: list[dict]) -> dict:
    return {
        "resourceType": "Bundle",
        "id": new_id(),
        "type": "collection",
        "timestamp": iso(datetime.now(timezone.utc).replace(tzinfo=None)),
        "entry": [{"fullUrl": f"urn:uuid:{r['id']}", "resource": r} for r in resources],
    }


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
    patient = build_patient(cohort, site)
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

def _coding(resource_field: dict, system: str) -> tuple[str, str]:
    """Return (code, display) for the coding with the given system, or ('', '')."""
    for coding in resource_field.get("coding", []):
        if coding.get("system") == system:
            return coding.get("code", ""), coding.get("display", "")
    return "", ""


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


def flatten_observation(r: dict) -> dict:
    loinc_code, loinc_display = _coding(r["code"], LOINC)
    row = {
        "observation_id": r["id"],
        "patient_id": r["subject"]["reference"].split("/")[1],
        "loinc_code": loinc_code,
        "description": loinc_display,
        "category": r["category"][0]["coding"][0]["code"],
        "effective_datetime": r["effectiveDateTime"],
        "value": "",
        "unit": "",
        "value_text": "",
    }
    if "valueQuantity" in r:
        row["value"] = r["valueQuantity"]["value"]
        row["unit"] = r["valueQuantity"]["unit"]
    elif "valueInteger" in r:
        row["value"] = r["valueInteger"]
    elif "valueCodeableConcept" in r:
        row["value_text"] = r["valueCodeableConcept"]["text"]
    return row


datetype_conversion = [
    "birth_date",
    "deceased_datetime",
    "onset_datetime",
    "recorded_date",
    "effective_datetime",
]

floattype_conversions = ["value"]


def csv_to_dataframe(rows: list[dict]) -> pd.DataFrame:
    df = pd.DataFrame(rows)
    for col in df:
        if col in datetype_conversion:
            df[col] = pd.to_datetime(df[col])
        if col in floattype_conversions:
            df[col] = df[col].map(lambda x: float(x) if x != "" else None)
    return df


def write_table(path: Path, rows: list[dict]) -> None:
    print(f"writing out {path}")
    if not rows:
        return
    df = csv_to_dataframe(rows)
    fp.write(path, df)
    print(f"Wrote {path}  ({len(rows)} rows)")


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------

def main() -> None:
    parser = argparse.ArgumentParser(
        description="Generate synthetic FHIR EHR data for diabetic retinopathy and aortic stenosis patients."
    )
    parser.add_argument("--patients", type=int, default=20, help="Number of patients (default 20)")
    parser.add_argument("--output", type=Path, default=Path("target"), help="Output directory")
    parser.add_argument("--seed", type=int, default=None, help="Random seed for reproducibility")
    parser.add_argument(
        "--site",
        choices=sorted(SITES),
        default="default",
        help="Hospital site profile (cohort balance, smoking prevalence, severity distribution)",
    )
    parser.add_argument(
        "--cohort",
        choices=["diabetic_retinopathy", "aortic_stenosis", "both"],
        default="both",
        help="Cohort to generate: diabetic_retinopathy, aortic_stenosis, or both (default both)",
    )
    args = parser.parse_args()

    if args.seed is not None:
        random.seed(args.seed)

    args.output.mkdir(parents=True, exist_ok=True)

    dr_prev = SITES[args.site]["dr_prevalence"]
    patients, conditions, observations = [], [], []

    for _ in range(args.patients):
        if args.cohort == "both":
            cohort = "diabetic_retinopathy" if random.random() < dr_prev else "aortic_stenosis"
        else:
            cohort = args.cohort
        bundle = generate_patient_record(cohort, args.site)
        for entry in bundle["entry"]:
            r = entry["resource"]
            rt = r["resourceType"]
            if rt == "Patient":
                patients.append(flatten_patient(r, cohort))
            elif rt == "Condition":
                conditions.append(flatten_condition(r))
            elif rt == "Observation":
                observations.append(flatten_observation(r))

    write_table(args.output / "patients.parq", patients)
    write_table(args.output / "conditions.parq", conditions)
    write_table(args.output / "observations.parq", observations)


if __name__ == "__main__":
    main()
