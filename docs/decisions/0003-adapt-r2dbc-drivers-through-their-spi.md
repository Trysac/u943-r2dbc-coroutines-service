# Adapt R2DBC drivers through their SPI

Status: accepted
Date: 2026-12-26

## Context

The library had a port shaped after R2DBC and no adapter, so it had never spoken to a database. Tests with PostgreSQL
showed two things the fake connection hid: a cancelled query goes on in the server, and `COMMIT` after a failed statement
is a silent rollback.

## Decision

Depend on `r2dbc-spi` and `kotlinx-coroutines-reactive`, not on a driver. What the SPI does not cover, stopping a query,
is a function that the application gives.

## Consequences

- Any driver works, and the application chooses its version.
- Who does not give `cancelQuery` depends on the statement timeout of the server.
