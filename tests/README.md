# CSIT - Continuous System Integration Test

## Overview

This directory contains **Continuous System Integration Tests (CSIT)** and the test tools they use
for the **NETCONF** project. The tests are written using PyTest and cover the core **NETCONF** and
**RESTCONF** functionality of the OpenDaylight distribution. They run directly against a
distribution built from this repository, together with its test tools, and do not depend on any
external repository of prebuilt artifacts such as Nexus.

## Test File Origin and History

The test data files and test tool scripts contained in this directory were originally created as
part of a separate testing project which used the Robot Framework library for system testing. As
part of moving to the more lightweight and simpler PyTest framework, some of the original test
files were reused.

## Directory Structure

| Directory         | Description                                                                                     |
| :---------------- | :---------------------------------------------------------------------------------------------- |
| `libraries`       | Test functions specific to the NETCONF test suites, and the suite settings.                     |
| `netconf_testlib` | Shared NETCONF and RESTCONF test library, published as the `netconf-testlib` package.           |
| `suites`          | The test suites, one directory per suite.                                                       |
| `tools`           | Custom test tools, such as the websocket and SSE receivers used to verify notification streams. |
| `variables`       | Test data, mostly templates used for the NETCONF and RESTCONF calls.                            |

The following directories are produced by a test run and are not tracked:

| Directory               | Description                                                                             |
| :---------------------- | :-------------------------------------------------------------------------------------- |
| `allure-results`        | Raw results the Allure report is generated from.                                        |
| `build_tools`           | Test tool jars (`netconf-testtool.jar`, `rest-perf-client.jar`) copied in by the build. |
| `opendaylight`          | The OpenDaylight distribution started for the single node tests.                        |
| `opendaylight-member-*` | One distribution per cluster member, started for the clustering tests.                  |
| `results`               | Test tool logs and performance metrics.                                                 |
| `tmp`                   | Temporary files, cleared at the start of every run.                                     |

## Test Execution

Tests can be executed using two primary methods:

### 1. Part of maven build

```sh
mvn clean install -Pintegration-tests
```

The `integration-tests` profile, enabled explicitly as above, unit tests and
builds the `netconf_testlib` wheel, replaces `tests/opendaylight` with a fresh copy of the
distribution built in `usecase/karaf`, copies the test tool jars into `tests/build_tools` and
runs PyTest during the `integration-test` phase, in a newly created virtual environment with the
built wheel installed. By default it selects `-m "(smoke and not performance) or always"`, which
is the smoke suites plus the readiness suite in `suites/ready`. In `deploy` it then publishes the
wheel, unless that version is already in Nexus.

Stopping after the `integration-test` phase and skipping unit tests and static analysis is
quicker for local work:

```sh
mvn clean integration-test -Pq,integration-tests
```

Individual suites can be selected by overriding the arguments passed on to PyTest. `tox.args`
replaces the default in full, the `-m` filter included, so every suite to run has to be named:

```sh
mvn clean integration-test -Pq,integration-tests -Dtox.args='-- suites/ready suites/CRUD'
```

To build the wheel, and publish it in `deploy`, without copying the distribution and running the
suites, set `skip.python.integration.tests`:

```sh
mvn clean deploy -Pintegration-tests -Dskip.python.integration.tests=true
```

Publishing is off by default and is enabled with `-Dskip.python.publish=false`.

### 2. Using tox command

Tests can also be run separately using the tox tool, which needs to be invoked from the tests
directory:

```sh
cd tests
tox -e integration-tests
```

Note that tox runs PyTest against whatever distribution is already in `tests/opendaylight` instead
of unpacking a fresh one as the maven build does. Started this way over a distribution left behind
by an earlier run, a suite finds the previous run's `System ready` line still in
`data/log/karaf.log` and carries on before the new instance is listening. Use the maven build
unless the distribution is known to be fresh.

The suites use the shared test libraries as installed packages: `netconf-testlib` from this
repository and `controller-testlib` from the controller project. `tox -e integration-tests` installs the
`netconf-testlib` wheel last built by `tox -e build` and pulls `controller-testlib` from the
package index, which has to be configured for pip, e.g.:

```sh
export PIP_EXTRA_INDEX_URL=<Nexus PyPI repository>/simple/
cd tests
tox -e build,pytest
```

The shared fixtures (ODL start and stop, Karaf markers, step tags, Allure step logging) come
from the libraries too. `conftest.py` loads them with
`pytest_plugins = ["controller_testlib.fixtures", "netconf_testlib.fixtures"]`, in that order,
and overrides the ones this project configures differently, such as `odl_features`, with
fixtures of the same name.

A change to `netconf_testlib` needs a bump of the `devN` part of its version in its
`pyproject.toml`, otherwise the `check-version-bump` verify job fails.

### Test results

Test results are evaluated using the allure reporting system. To view the generated test report run
the following command:

```sh
allure serve tests/allure-results/
```
