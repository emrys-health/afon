"""
Synthetic FHIR R4 EHR data generator, for one cohort per run:

  nsclc                 non-small cell lung cancer, from a structural causal model with a known treatment effect
                        (synthetic_ehr_nsclc.py); site: emrys
  diabetic_retinopathy  diabetic retinopathy, graded by severity (synthetic_ehr_dr_as.py); sites: london, north-west
  aortic_stenosis       aortic stenosis, graded by severity (synthetic_ehr_dr_as.py); sites: london, north-west

Writes typed parquet tables (patients.parq, conditions.parq, observations.parq; nsclc also medication_requests.parq,
ground_truth.parq and ground_truth.json) in the output directory.  The code shared by the cohorts is in
synthetic_ehr_common.py.

Usage (in the common afon python env, see README.md):
    python synthetic_ehr.py --cohort nsclc --patients 800 --site emrys --seed 1 --output target/emrys
    python synthetic_ehr.py --cohort aortic_stenosis --patients 800 --site london --seed 1 --output target/london

Examples:

python synthetic_ehr.py --cohort nsclc --patients 800 --site emrys --seed 0 --output target/emrys
python synthetic_ehr.py --cohort aortic_stenosis --patients 800 --site north-west --seed 5 --output target/north-west/cvd
"""

from __future__ import annotations

import argparse
import random
from pathlib import Path

import synthetic_ehr_dr_as
import synthetic_ehr_nsclc

# The sites of each cohort: nsclc has its own, and each Data Provider's site (london, north-west) holds both of the others, one in each
# of its catalogs, with the case mix of the site.
SITES_OF_COHORT = {
    "nsclc": sorted(synthetic_ehr_nsclc.SITES),
    "diabetic_retinopathy": ["london", "north-west"],
    "aortic_stenosis": ["london", "north-west"],
}
COHORTS = list(SITES_OF_COHORT)


def sites_of(cohort: str) -> list[str]:
    """The sites of the cohort."""
    return SITES_OF_COHORT[cohort]


def main() -> None:
    parser = argparse.ArgumentParser(description="Generate synthetic FHIR EHR data.")
    parser.add_argument("--patients", type=int, default=20, help="Number of patients (default 20)")
    parser.add_argument("--output", type=Path, default=Path("target"), help="Output directory")
    parser.add_argument("--seed", type=int, default=None, help="Random seed for reproducibility")
    parser.add_argument(
        "--cohort", choices=COHORTS, required=True,
        help="Cohort to generate",
    )
    parser.add_argument(
        "--site", default=None,
        help="Site profile, specific to the cohort: " + "; ".join(f"{c}: {', '.join(sites_of(c))}" for c in COHORTS) + " (default: the first of the cohort)",
    )
    parser.add_argument(
        "--unmeasured-confounding", choices=sorted(synthetic_ehr_nsclc.UNMEASURED_CONFOUNDING), default=None,
        help="nsclc only: strength of a latent frailty confounder in the structural model (default none)",
    )
    args = parser.parse_args()

    if args.site is None:
        args.site = sites_of(args.cohort)[0]
    if args.site not in sites_of(args.cohort):
        parser.error(f"invalid --site '{args.site}' for cohort '{args.cohort}', choose from: {', '.join(sites_of(args.cohort))}")
    if args.unmeasured_confounding is not None and args.cohort != "nsclc":
        parser.error("--unmeasured-confounding applies to the nsclc cohort only")

    if args.seed is not None:
        random.seed(args.seed)

    if args.cohort == "nsclc":
        synthetic_ehr_nsclc.run(
            args.patients, args.site, args.output, args.seed, args.unmeasured_confounding or "none"
        )
    else:
        synthetic_ehr_dr_as.run(args.patients, args.site, args.output, args.cohort)


if __name__ == "__main__":
    main()
