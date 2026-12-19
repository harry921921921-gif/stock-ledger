<div align="center">

# stock-ledger

**A self-hosted ledger for Taiwan stocks and the loans that paid for them**

[![CI](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/harry921921921-gif/stock-ledger/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-blue)
![Spring Boot 4](https://img.shields.io/badge/Spring%20Boot-4-green)
![MySQL 8.4](https://img.shields.io/badge/MySQL-8.4-orange)
![License: MIT](https://img.shields.io/badge/License-MIT-lightgrey)

English | [繁體中文](README.zh-TW.md)

[Features](#features) • [Getting started](#getting-started) • [How it works](#how-it-works) • [Known limitations](#known-limitations) • [Documentation](#documentation)

</div>

stock-ledger tracks Taiwan-listed stocks together with the money borrowed to buy them, such as stock-pledge loans and personal credit loans. Once a month it answers two questions:

1. **What did the borrowed money turn into, and what is it worth now?**
2. **Does my fixed income cover the interest and my fixed expenses?**

You enter your trades, loans and cash movements. The app fetches prices, dividends and corporate actions from the official exchanges and calculates everything else. Each user sees only their own data.

> [!NOTE]
> The user interface is in Traditional Chinese, because the app is built for the Taiwan market.

## Features

**Your money**

- **Overview**: net worth, a breakdown of this month's change (price moves, realized gains, dividends, interest, deposits, spending), stock return, annualized return (XIRR), and what the borrowed money has earned after interest.
- **Stocks**: holdings, cost, unrealized gains, and dividends received and expected. Brokerage fees, securities transaction tax and the NHI supplementary premium are calculated on every trade, and you can replace them with the amounts on your broker's statement.
- **Funding**: stock-pledge and credit loans with daily interest, monthly installments or bullet repayment. Maintenance-ratio warnings include how much to top up.
- **Total assets**: an asset allocation ranking and a net worth history chart. Cash balances are derived from events and can be reconciled against your bank.
- **Recurring items and cash flow**: monthly income and expenses are posted automatically, with a 12-month cash flow forecast.

**Corporate actions**

- **Splits and reverse splits** are recorded automatically from TWSE and TPEx announcements. Pledged collateral is adjusted in the same step, and you are reminded when an announcement needs your input.
- **Capital reductions**: you enter the exchange ratio and the cash refund from the shareholder notice. The refund goes to your settlement account and is taken off your cost. When a stock you hold resumes trading after a reduction, the overview reminds you to record it.

**Tools and data**

- **Return calculator**: projects a lump sum plus a monthly contribution. It can fill in a stock's total-return annualized rate since listing, adjusted for dividends, splits, reverse splits, par value changes and capital reductions.
- **Market data**: closing prices, dividends and split announcements are fetched every weekday at 14:10 (Taipei time).
- **Your data, your files**: export your raw data as CSV files in a zip, and keep encrypted backups that run on a schedule.
- **First-run setup**: a step-by-step guide for entering your opening accounts, loans and holdings.

All market data comes only from the Taiwan Stock Exchange (TWSE) and the Taipei Exchange (TPEx). Supported securities are listed and OTC common stocks, ETFs and bond ETFs.

## Getting started

### Prerequisites

- [Docker Desktop](https://www.docker.com/products/docker-desktop/) (or Docker Engine with Compose)

### Run with Docker

1. Copy the example settings file, then replace every password and key in it.

   ```bash
   cp .env.example .env
   ```

   On Windows PowerShell, use `Copy-Item .env.example .env`.

   > [!IMPORTANT]
   > `ADMIN_PASSWORD` must be at least 8 characters, or the app will not start the first time. Never commit `.env`; it is already in `.gitignore`.

2. Start the app and the database. The first build takes a few minutes.

   ```bash
   docker compose up -d --build
   ```

3. Open http://localhost:8080 and sign in with `ADMIN_USERNAME` and `ADMIN_PASSWORD` from `.env`.

> [!TIP]
> The admin account is created only on the first start, while the database has no users. Changing `.env` later does not change an existing account.

On the first start the app downloads the stock list, then prepares the return calculator's history in the background. This takes about 15 minutes, and the rest of the app works in the meantime.

To view the logs or stop the app:

```bash
docker compose logs -f app
docker compose down
```

Your data stays in the `db-data` volume after `docker compose down`.

### Update to a new version

Pull the new code and run `docker compose up -d --build` again. Database changes are applied automatically when the app starts.

### Run the tests

The integration tests start a real MySQL with Testcontainers, so Docker must be running.

```bash
./mvnw test
```

On Windows, use `.\mvnw.cmd test`.

## How it works

| Area | Choice |
| --- | --- |
| Backend | Java 21, Spring Boot 4, Spring Security, Spring Data JPA |
| UI | Thymeleaf server-side pages and Chart.js, with no frontend framework |
| Database | MySQL 8.4, with schema changes managed by Flyway |
| Tests | JUnit 5, MockMvc, Testcontainers |
| Deployment | Docker Compose. An optional Caddy overlay adds HTTPS for a public demo site |

These rules hold across the code base:

- **Layers**: `controller` → `service` → `repository`. Controllers never call repositories, and templates never calculate numbers.
- **Formulas are plain Java**: fees, taxes, interest, amortization, maintenance ratio, XIRR, corporate actions and return projections are `calculator` classes with no Spring dependency, and each one has unit tests.
- **Exact money**: amounts, rates and prices are always `BigDecimal`, and every division names its `RoundingMode`. Rates and thresholds are read from a table by effective date, never hard-coded.
- **Events, not balances**: only raw events are stored. Holdings, balances and returns are derived from them. Voiding uses a flag, and every edit keeps the previous revision.
- **Built to last 50+ years**: dates use `DATE` or `DATETIME`, never `TIMESTAMP` (which ends in 2038). Applied migrations are never edited; every schema change is a new migration.
- **Per-user isolation**: every query is scoped to the signed-in user, whose id comes from Spring Security and never from the request. Passwords are hashed with BCrypt.
- **Local only by default**: the app (8080) and MySQL (3307) bind to `127.0.0.1`. To expose the app, put an HTTPS reverse proxy in front of it.

### Backups

The `backup` container checks the database on weekdays at 14:10 and writes an encrypted backup only when the data has changed. It keeps 30 backups by default. See [docs/backup.md](docs/backup.md) for settings and restore steps.

> [!WARNING]
> Store `BACKUP_PASSPHRASE` in a password manager. A backup cannot be restored without it.

## Known limitations

- **Capital reduction numbers are entered by hand.** The official tables list the date and prices but not the exchange ratio or the refund, so you copy them from the shareholder notice. The app reminds you, but does not guess.
- **Cash paid for fractional shares is not recorded.** After a reverse split or a capital reduction, the issuer pays cash for shares below one whole share. Record it as a cash movement when you receive it.
- **Return calculator history starts at a fixed date**: 2004-02-11 for TWSE ETFs, 2008-01-01 for TPEx ETFs, 2011-01-01 for TWSE stocks and 2013-01-01 for TPEx stocks. Older securities, such as 0050, start on that date, and the page shows a note.
- **TPEx par value changes and TPEx ETF reverse splits** are not in the return calculator's history, because no official table covers them. TPEx results show a note.
- Mergers, delistings and code changes are not supported yet.
- Emerging-market (興櫃) stocks, warrants, convertible bonds and foreign stocks are not supported.
- Projections exclude fees, taxes and the NHI premium. Past performance does not guarantee future results.

## Documentation

- [docs/spec.md](docs/spec.md): the full specification, with formulas, rounding rules and the decision log (section 8). It is written in Chinese.
- [docs/backup.md](docs/backup.md): backup and restore.
- [docs/admin-recovery.md](docs/admin-recovery.md): what to do when the only admin forgets their password. It is written in Chinese.
- [docs/demo.md](docs/demo.md): running the public demo site, with a demo account that resets every day.
- [CLAUDE.md](CLAUDE.md): the development rules for architecture, calculations, the database and security.
