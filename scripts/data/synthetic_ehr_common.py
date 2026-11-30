"""
Code shared by the synthetic FHIR R4 EHR generators (see synthetic_ehr.py): the terminology, the common
vitals/labs, the Patient/Condition/Observation builders, the Observation flattening and the typed parquet writing.
"""

from __future__ import annotations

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

def build_patient(site: str, display: str, birth_years: tuple[int, int]) -> dict:
    gender = random.choice(["male", "female"])
    first = random.choice(FIRST_NAMES[gender])
    last = random.choice(LAST_NAMES)
    birth_year = random.randint(*birth_years)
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
        "managingOrganization": {"reference": f"Organization/{site}", "display": display},
    }


def build_condition(
    patient_id: str,
    snomed: tuple[str, str],
    icd10: tuple[str, str],
    onset: datetime,
    category: str = "problem-list-item",
    severity: str | None = None,
    stage: tuple[str, str] | None = None,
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
    if stage is not None:
        condition["stage"] = [
            {
                "summary": codeable_concept(SNOMED, *stage),
                "type": codeable_concept(SNOMED, "260998006", "Clinical staging (qualifier value)"),
            }
        ]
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


# ---------------------------------------------------------------------------
# Bundle
# ---------------------------------------------------------------------------

def _bundle(resources: list[dict]) -> dict:
    return {
        "resourceType": "Bundle",
        "id": new_id(),
        "type": "collection",
        "timestamp": iso(datetime.now(timezone.utc).replace(tzinfo=None)),
        "entry": [{"fullUrl": f"urn:uuid:{r['id']}", "resource": r} for r in resources],
    }


# ---------------------------------------------------------------------------
# Flattening FHIR resources into typed parquet tables
# ---------------------------------------------------------------------------

def _coding(resource_field: dict, system: str) -> tuple[str, str]:
    """Return (code, display) for the coding with the given system, or ('', '')."""
    for coding in resource_field.get("coding", []):
        if coding.get("system") == system:
            return coding.get("code", ""), coding.get("display", "")
    return "", ""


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
    "authored_on",
]

inttype_conversions = ["egfr_positive", "ecog", "died"]

floattype_conversions = [
    "age", "value", "frailty", "albumin", "frequency", "period_days",
    "propensity", "p0", "p1", "y0", "y1", "y_obs", "progression_days",
]


def csv_to_dataframe(rows: list[dict]) -> pd.DataFrame:
    df = pd.DataFrame(rows)
    for col in df:
        if col in datetype_conversion:
            df[col] = pd.to_datetime(df[col])
        if col in inttype_conversions:
            df[col] = df[col].astype(int)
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
