# TLA+ specs

TLA+ specifications for Aeron Cache. This is a plain directory, not a Gradle module.

## Running

From the repository root:

```
make tla
```

Or check a single spec from this directory:

```
./check.sh specs/updatestream
```

You need a JDK, `curl` and `sha256sum`. The script downloads a pinned `tla2tools.jar` into `build/`
the first time, then:

1. parses every `.tla` file with SANY, which catches syntax errors and undefined operators
2. model checks every `MC*.cfg` with TLC, which catches invariant violations and deadlocks

Each model has five minutes to finish; set `TLC_TIMEOUT` (for example `TLC_TIMEOUT=30m`) to change that.
CI runs the same script when anything in this directory changes (`.github/workflows/tla.yml`).

## Specs

| Spec | Describes |
|---|---|
| [UpdateStream](specs/updatestream/UpdateStream.tla) | Starter example: a subscriber applying a backend's ordered updates never diverges from it |

## Adding a spec

Give each spec its own directory under `specs/`:

- `Foo.tla`: the specification
- `MCFoo.tla`: extends `Foo` with whatever TLC needs to keep the state space finite
- `MCFoo.cfg`: the constants, and the invariants and properties to check

The script finds new files by itself. Keep the models small enough for a pull request check.

TLC checks the design in the spec, not the Java code that implements it.
