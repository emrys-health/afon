# Synthetic EHR

One cohort per run (`--cohort`): `nsclc` (default, with a known treatment effect, see `ground_truth.*`), `diabetic_retinopathy`,
`aortic_stenosis` or `dr_as_mixed` (a mix of the last two, each patient has one of the two). The sites are specific to the cohort: `emrys` for `nsclc`; `london`, `north-west` for the others (the envs `lon` and `nw`, the project stacks of the Data Providers, also accepted as the site).

Runs in the common python env at scripts/python (see `python/setup.sh`), which includes fastparquet.

Generate and import into the env of a site, with either of:

    ./afon.sh -a data-synthetic-ehr --site <site> [--cohort <cohort>]
    afon-cli.sh data-synthetic-ehr --site <site> [--cohort <cohort>]

The parquet files are written to `$AFON_ROOT/target/synthetic-ehr/<site>` by default (see `--output`).

To only generate, in the common python env (with `AFON_ROOT` set to the afon root):

    source $AFON_ROOT/scripts/python/python-source.sh
    python scripts/data/synthetic_ehr.py --cohort <cohort> --patients 800 --site <site> --seed 1 --output target/<site>

The code shared by the cohorts is in `synthetic_ehr_common.py`; the models are in `synthetic_ehr_nsclc.py` and `synthetic_ehr_dr_as.py`.

## Project data

In project mode, the Data Providers `lon` and `nw` (the sites `london` and `north-west`, which `--site` also takes as `lon` and `nw`)
are written as the admin of their own Polaris, in the `staging` namespace of their own catalog (`cvd` at `lon`, `diab` at `nw`,
the first of the catalogs of the project stack's `project.yaml`, or `--catalog`), which no project may read until a table is released.

Generate and import into the project stack of each Data Provider:

    afon-cli.sh data-synthetic-ehr --site london --cohort dr_as_mixed
    afon-cli.sh data-synthetic-ehr --site north-west --cohort dr_as_mixed

It generates the parquet files in `$AFON_ROOT/target/synthetic-ehr/<site>` (`--patients`, `--seed`, `--output`, as above), then runs
the importer in the project stack, which names each table after its parquet file (`patients`, `conditions`, `observations`):

    afon-cli.sh manage-project-stack run lon spark-test-importer azure cvd staging any target/synthetic-ehr/london

(`<cloud> <catalog> <namespace> <table> <dir>`: the `<table>` is not used by the importer, `any` is only a placeholder for the
argument, which the Spark runner requires, whatever its value.)

Release the tables from `staging` to the namespace that the TREs read, one table at a time (`manage-data release <catalog> <table>`),
once the TRE has been let in (`manage-data grant <project-stack> <catalog>`, which may have been run already):

    afon-cli.sh manage-project-stack run lon manage-data grant cvd-2026 cvd
    afon-cli.sh manage-project-stack run lon manage-data release cvd patients
    afon-cli.sh manage-project-stack run lon manage-data release cvd conditions
    afon-cli.sh manage-project-stack run lon manage-data release cvd observations

    afon-cli.sh manage-project-stack run nw manage-data grant diab-2026 diab
    afon-cli.sh manage-project-stack run nw manage-data release diab patients
    afon-cli.sh manage-project-stack run nw manage-data release diab conditions
    afon-cli.sh manage-project-stack run nw manage-data release diab observations

Check what the Data Providers hold, in `staging` after the import and in `released` after the release, and what each TRE may read:

    afon-cli.sh manage-project-stack run lon manage-data show
    afon-cli.sh manage-project-stack run nw manage-data show

Check that a member of a TRE reads what its Data Provider has released, with `project-reads-synthetic-ehr.ipynb`: run it in the JupyterHub pod of the member (eg alice in `cvd-2026`, who then reads `lon`), signed in to the hub. Copy it in with
`afon-cli.sh manage-project-stack run cvd-2026 kube-user-cp --user alice to <path>`, or upload it in JupyterLab.
