# Categorization on edition 2 (ten years of synthetic data)

- Commit: `cfa07d109d7ec294d121212f2c8c57bbbcb9d26d` (working tree dirty)
- Started: 2026-12-04T15:40:46.597864Z
- Data: edition 2, seed 20261202, 10012 transactions in 688 statements, SHA-256 `fdd7a22a1d5d12ad99da89d39b671dc9790a862ac6ff56b5b269ceeb97bab1b1`
- Corgi: Path: Cloud (Amazon Bedrock), categorization model `us.anthropic.claude-haiku-4-5-20251001-v1:0`, embedding model `amazon.titan-embed-text-v2:0`
- `finalysis.ai.categorization.min-confidence`: 0.8
- `finalysis.ai.categorization.batch-size`: 25
- `finalysis.ai.categorization.max-items-per-run`: 500

Scored against the generator's answer key (`answer-key.csv`, the category of every transaction). The labels are never written to the database. A merchant is a cleaned merchant and a direction. A single run.

## Summary

| | Transactions | Merchants |
|---|---:|---:|
| Total | 10012 | 203 |
| Categorized by the rules (rule coverage) | 7627 (76.2%) | 118 (58.1%) |
| Categorized by Corgi (AI share) | 1882 (18.8%) | 74 (36.5%) |
| Left for review (review rate) | 503 (5.0%) | 11 (5.4%) |
| Wrong against the key | 169 (1.7%) | 5 (2.5%) |
| Correct against the key | 9340 (93.3%) | 187 (92.1%) |

Rules alone, before Corgi ran: 7627 of 10012 transactions (76.2%), 118 of 203 merchants (58.1%); 0 transactions wrong.

## Wrong against the key

| Merchant | Direction | Key | Predicted | By | Transactions |
|---|---|---|---|---|---:|
| GRANITE MUTUAL AUTO INSURANCE | OUT | Transportation | Shopping | AI | 114 |
| SPARKLE BAY CAR WASH | OUT | Transportation | Shopping | AI | 28 |
| TREADWELL TIRE BRAKE | OUT | Transportation | Shopping | AI | 25 |
| GLOBALTEK DIGITAL SVCS | OUT | Shopping | Subscriptions | AI | 1 |
| TWO RIVERS MOVING STORAGE | OUT | Housing | Shopping | AI | 1 |

## Left for review

| Merchant | Direction | Key | Category | Reason | Transactions |
|---|---|---|---|---|---:|
| PETROLINE | OUT | Transportation | — | LOW_CONFIDENCE | 256 |
| LAKESHORE AUTO FINANCE LOAN PMT | OUT | Transportation | — | LOW_CONFIDENCE | 60 |
| SALTMARSH SEAFOOD CO | OUT | Groceries | — | LOW_CONFIDENCE | 56 |
| TRAILHEAD MAPS PRO | OUT | Subscriptions | — | LOW_CONFIDENCE | 33 |
| MELODIA HIFI | OUT | Subscriptions | — | LOW_CONFIDENCE | 24 |
| CLOUDNEST STORAGE | OUT | Subscriptions | — | LOW_CONFIDENCE | 22 |
| KESTREL SPORTING CO | OUT | Shopping | — | LOW_CONFIDENCE | 21 |
| TALLOW WICK CANDLE CO | OUT | Shopping | — | LOW_CONFIDENCE | 20 |
| LITTLE ACORN KIDS | OUT | Shopping | — | LOW_CONFIDENCE | 9 |
| COBBLESTONE SHOE CO | OUT | Shopping | — | LOW_CONFIDENCE | 1 |
| WIRE TRANSFER OUT CEDAR RIDGE TITLE CO | OUT | Mortgage | — | LOW_CONFIDENCE | 1 |

## Times and cost

- Import of 688 statements (with the rules): 39781 ms
- Corgi's run (embeddings and model calls): 43570 ms
- Last pass's status: DONE
- Passes: 1
- Merchants sent to the model: 85
- of them with examples: 0
- Answers below the threshold: 11
- Invalid answers: 0
- Payments to a person, never sent: 0
- Held back by redaction: 0
- Merchants still waiting: 0
- Model calls: 4
- Retries: 0
- Input tokens: 4208
- Output tokens: 1451
- Embedding calls: 201
- Merchants embedded: 201
- Embedding input tokens: 1553
- Cost is a lower bound (a call reported no usage): false
- Estimated cost: $0.012640
