# Changelog

All notable changes to this project are documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project
adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Fixed

- `OrderService` made up an identifier when the database gave none, and its `INSERT` did not name the columns.
- A transaction whose block hid a failed statement ended as if it had been committed.
- Closing a connection over a dead network kept its place in the pool for ever.

### Added

- `R2dbcConnectionFactory`: the pool works with real R2DBC drivers.
- Add suspending `CoroutinePool`, cancellation-safe `transaction` extension, `EventLoopGuard` and `blocking` helper, `OrderService`, and typed `ServiceException`/`PoolException` bounds.
- Initial project structure from the factory utility template.
