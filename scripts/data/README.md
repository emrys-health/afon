# Synthetic EHR

One cohort per run (`--cohort`):

| Cohort | Sites | Data |
|---|---|---|
| `nsclc` | `emrys` | non-small cell lung cancer, with a known treatment effect, see `ground_truth.*` |
| `aortic_stenosis` | `london` (the env `lon`), `north-west` (the env `nw`) | aortic stenosis |
| `diabetic_retinopathy` | `london`, `north-west` | diabetic retinopathy |

`--cohort` defaults to that of `emrys`, and `lon` and `nw` are also accepted as the site. The sites of the Data Providers each hold both cohorts, one in each of their
catalogs (see [Project data](#project-data)), with the case mix of the site: a member of a TRE sees the disease of the catalog that its project reads.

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
are written as the admin of their own Polaris, in the `staging` namespace of each of their catalogs (those of the project stack's `project.yaml`,
`cvd` and `diab` at both), which no project may read until a table is released. Each catalog has the cohort that its name says: `cvd` (cardiovascular)
has `aortic_stenosis` and `diab` (diabetes) has `diabetic_retinopathy`. `--catalog` writes one catalog only, and `--cohort` the catalog of the cohort.

Generate and import into the project stack of each Data Provider:

    afon-cli.sh data-synthetic-ehr --site london
    afon-cli.sh data-synthetic-ehr --site north-west

The seed defaults to `11` for `london` and `22` for `north-west` (`--seed` overrides it), so that the two Data Providers hold different data of the same cohort.

For each catalog it generates the parquet files in `$AFON_ROOT/target/synthetic-ehr/<site>/<catalog>` (`--patients`, `--output`, as above), then runs
the importer in the project stack, which names each table after its parquet file (`patients`, `conditions`, `observations`):

    afon-cli.sh manage-project-stack run lon spark-test-importer azure cvd staging any target/synthetic-ehr/london/cvd

(`<cloud> <catalog> <namespace> <table> <dir>`: the `<table>` is not used by the importer, `any` is only a placeholder for the
argument, which the Spark runner requires, whatever its value.)

Release the tables from `staging` to the namespace that the TREs read, once the TRE has been let in (`manage-data grant <project-stack> <catalog>`, which may have been run already).
`manage-data release <catalog>` releases every table of `staging`; `manage-data release <catalog> <table>` releases one:

    afon-cli.sh manage-project-stack run lon manage-data grant cvd-2026 cvd
    afon-cli.sh manage-project-stack run lon manage-data grant diab-2026 diab
    afon-cli.sh manage-project-stack run lon manage-data release cvd
    afon-cli.sh manage-project-stack run lon manage-data release diab

    afon-cli.sh manage-project-stack run nw manage-data grant cvd-2026 cvd
    afon-cli.sh manage-project-stack run nw manage-data grant diab-2026 diab
    afon-cli.sh manage-project-stack run nw manage-data release cvd
    afon-cli.sh manage-project-stack run nw manage-data release diab

Releasing every table releases whatever `staging` holds, eg `smoke_test_unreleased` of the smoke test, which the TREs' notebooks expect to be refused: name the tables then.
If a table is in `staging` and in the namespace that the TREs read, nothing is released, and the command says which: drop one of them.

To replace the tables that are released, drop them first (`--namespace released`, as `drop` takes `staging` by default), which the TREs then cannot read until the
new ones are released, write the data again and release it. A table that is in both namespaces cannot be released:

    afon-cli.sh manage-project-stack run lon manage-data drop cvd patients --namespace released
    afon-cli.sh manage-project-stack run lon manage-data drop cvd conditions --namespace released
    afon-cli.sh manage-project-stack run lon manage-data drop cvd observations --namespace released

Drop a table from `staging` with the same command without `--namespace`.

Check what the Data Providers hold, in `staging` after the import and in `released` after the release, and what each TRE may read:

    afon-cli.sh manage-project-stack run lon manage-data show
    afon-cli.sh manage-project-stack run nw manage-data show

Check that a member of a TRE reads what its Data Provider has released, with `project-reads-synthetic-ehr.ipynb`: run it in the JupyterHub pod of the member (eg alice in `cvd-2026`, who then reads `lon` and `nw`), signed in to the hub. Copy it in with
`afon-cli.sh manage-project-stack run cvd-2026 kube-user-cp --user alice to <path>`, or upload it in JupyterLab.
