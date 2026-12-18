<div align="center">

# stock-ledger

**A personal ledger for Taiwan stocks bought with borrowed money**

[![CI](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-green)
![MySQL 8.4](https://img.shields.io/badge/MySQL-8.4-orange)

English | [繁體中文](README.zh-TW.md)

[Features](#features) • [Getting started](#getting-started) • [Design](#design) • [Known limitations](#known-limitations)

</div>

stock-ledger is a self-hosted web app that tracks Taiwan-listed stocks together with the loans that paid for them, such as stock-pledge loans and personal credit loans. It answers two questions every month:

1. **What did the borrowed money turn into, and what is it worth now?**
2. **Does my fixed income cover the interest and my fixed expenses?**

Every number is calculated from your own transactions and from official exchange data. Each user sees only their own data.

> [!NOTE]
> The user interface is in Traditional Chinese, because the app is built for the Taiwan market.

## Features

- **Overview**: net worth, a breakdown of this month's change (price moves, realized gains, dividends, interest, deposits, spending), stock return and annualized return (XIRR), and how much the borrowed money has earned after interest.
- **Stocks**: holdings, cost, unrealized gains, dividends received and expected. Brokerage fees, securities transaction tax and the NHI supplementary premium are calculated on every trade.
- **Funding**: stock-pledge and credit loans with daily interest, monthly installments or bullet repayment, and maintenance-ratio warnings with a top-up estimate.
- **Total assets**: an asset allocation ranking and a net worth history chart. Cash balances are derived from events and can be reconciled.
- **Recurring items and cash flow**: monthly income and expenses are posted automatically, with a 12-month cash flow forecast.
- **Return calculator**: projects a lump sum plus a monthly contribution. It can also fill in a stock's total-return annualized rate since listing, adjusted for dividends, splits, reverse splits, par value changes and capital reductions.
- **Market data**: closing prices, dividends and split announcements are fetched every trading day at 14:10 (Taipei time).
- **First-run setup**: a step-by-step guide for entering opening accounts, loans and holdings.

All market data comes only from the official sources: the Taiwan Stock Exchange (TWSE) and the Taipei Exchange (TPEx). Supported securities are listed and OTC common stocks, ETFs and bond ETFs.

## Getting started

### Prerequisites

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (or Docker Engine with Compose)

### Run with Docker

1. Copy the example settings file, then replace every password and key in it.

   ```bash
   cp .env.example .env
   ```

   On Windows PowerShell, use `Copy-Item .env.example .env` instead.

   > [!IMPORTANT]
   > `ADMIN_PASSWORD` must be at least 8 characters, or the app will not start the first time. Never commit `.env`; it is already in `.gitignore`.

2. Start the app and the database. The first build takes a few minutes.

   ```bash
   docker compose up -d --build
   ```

3. Open http://localhost:8080 and sign in with `ADMIN_USERNAME` and `ADMIN_PASSWORD` from `.env`.

> [!TIP]
> The admin account is created only on the first start, while the database has no users. Changing `.env` later does not change an existing account.

The first start also downloads the stock list. Historical price adjustment data for the return calculator is prepared in the background, which takes about 6 minutes. The rest of the app can be used in the meantime.

To view the logs or stop the app:

```bash
docker compose logs -f app
docker compose down
```

Your data stays in the `db-data` volume after `docker compose down`.

### Run the tests

The integration tests start a real MySQL with Testcontainers, so Docker must be running.

```bash
./mvnw test
```

On Windows, use `.\mvnw.cmd test`.

## Design

| Area | Choice |
| --- | --- |
| Backend | Java 21, Spring Boot 4, Spring Security, Spring Data JPA |
| UI | Thymeleaf server-side pages and Chart.js, with no frontend framework |
| Database | MySQL 8.4, with schema changes managed by Flyway |
| Tests | JUnit 5, MockMvc, Testcontainers |
| Deployment | Docker Compose. An optional Caddy overlay provides HTTPS for a public demo site |

The rules below are enforced throughout the code base.

- **Layers**: `controller` → `service` → `repository`. Controllers never call repositories, and templates never calculate numbers.
- **Formulas live in plain Java**: fees, taxes, interest, amortization, maintenance ratio, XIRR and return projections are separate `calculator` classes with no Spring dependency, and each one has unit tests.
- **Exact money**: amounts, rates and prices are always `BigDecimal`, and every division names its `RoundingMode`. Rates and thresholds are read from a table by effective date, so they are never hard-coded.
- **Events, not balances**: only raw events are stored. Holdings, balances and returns are derived from them. Voiding uses a flag, and every edit keeps the previous revision.
- **Built to last 50+ years**: dates use `DATE`/`DATETIME` (never `TIMESTAMP`, which ends in 2038). Applied migrations are never edited; every schema change is a new migration.
- **Per-user isolation**: every query is scoped to the signed-in user's id, which is taken from Spring Security and never from request parameters. Passwords are hashed with BCrypt.
- **Local only by default**: the app (8080) and MySQL (3307) bind to `127.0.0.1`. To expose the app, put an HTTPS reverse proxy in front of it.

### Backups

The `backup` container checks the database on weekdays at 14:10 and writes an encrypted backup only when the data has changed. It keeps 30 backups by default. See [docs/backup.md](docs/backup.md) for settings and restore steps.

> [!WARNING]
> Store `BACKUP_PASSPHRASE` in a password manager. A backup cannot be restored without it.

## Known limitations

- **Capital reductions on holdings are not applied.** When a stock you hold reduces its capital, the share count and any cash returned are not adjusted yet. The return calculator does include capital reductions.
- **Return calculator history starts at a fixed date.** History starts on 2010-01-04 for TWSE ETFs, 2008-01-01 for TPEx ETFs, 2011-01-01 for TWSE stocks and 2013-01-01 for TPEx stocks. Older securities, such as 0050, are calculated from that date, and the page shows a note.
- **TPEx par value changes and ETF reverse splits** are not in the calculator's history, because no official table covers them. TPEx stocks show a note.
- Emerging-market (興櫃) stocks, warrants, convertible bonds and foreign stocks are not supported.
- Projections exclude fees, taxes and the NHI premium. Past performance does not guarantee future results.

## Documentation

- [docs/spec.md](docs/spec.md): the full specification, with formulas, rounding rules and the decision log (section 8). It is written in Chinese.
- [docs/backup.md](docs/backup.md): backup and restore.
- [docs/demo.md](docs/demo.md): running the public demo site with a demo account that resets every day.
- [CLAUDE.md](CLAUDE.md): the development rules for architecture, calculations, the database and security.
