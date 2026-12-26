# Watching CKA (`/actuator/prometheus`)

CKA publishes numbers about itself at `/actuator/prometheus`, in the format
[Prometheus](https://prometheus.io) reads. CKA does not include Prometheus, a dashboard or alerts: use the ones
your organisation has.

## Who can read them

- **A signed-in administrator**, in a browser: <http://localhost:8080/actuator/prometheus>.
- **Prometheus, with a key.** It opens this one address and nothing else. Make one from `app/`, then restart the
  back end:

  ```bash
  (umask 077; openssl rand -hex 32 | tr -d '\n' >data/secrets/cka.metrics.key)
  ```

  ```yaml
  scrape_configs:
    - job_name: cka
      metrics_path: /actuator/prometheus
      authorization:
        credentials_file: /path/to/cka.metrics.key
      static_configs:
        - targets: ["localhost:8080"]
  ```

Nobody else can. CKA also refuses a host name it does not know, so if Prometheus reaches it by another name,
add that name to `CKA_ALLOWED_HOSTS`.

**These steps are for the stack in `app/docker-compose.yml`.** The production one
([PR 68](https://github.com/JamesTwisleton/capture-knowledge-action/pull/68)) publishes no port for the back end, on
purpose. There, Prometheus would have to join the back end's Docker network, and the name it uses would have to be
allowed in the Compose file. Nobody has set that up or tried it.

**No meeting text, title, person, ticket or key is in a metric.** Labels hold only a step, a connection, an event
type, a vendor or a kind of error.

## What an operator asks

| Question | Metric |
|---|---|
| How many meetings wait? | `cka_events_waiting`, by `step`. Each meeting is one event in the queue of `summarise`, then `knowledge`, then `action`. `audit` and `triage` see every event, so do not add them |
| How many are being handled? | `cka_step_active_seconds_count`, by `step` |
| How many have failed and need a person? | `cka_events_failed`, by `step`. It includes one being retried. One meeting can fail in several steps, so the sum can be more than the number of meetings |
| How long does a step take? | `sum by (step) (increase(cka_step_seconds_sum[1d])) / sum by (step) (increase(cka_step_seconds_count[1d]))`. `cka_step_seconds_max` is the slowest of the last few minutes |
| How often does a step fail? | `cka_step_seconds_count{error!="none"}` |
| How many meetings were captured, summarised, stored? | `cka_events_published_total`, by `event`: `ContentCaptured`, `ContentSummarised`, `KnowledgeStored`. A meeting captured twice counts twice, and a result that a retry only had to hand on is not counted |
| How many calls to a model, and how many failed? | `cka_model_calls_seconds_count`, by `vendor` and `error`. `OTHER` is how a refusal by Claude appears, and `LENGTH` is an answer cut short. CKA's own checks are calls too: one an hour for each paid connection, or one every 5 minutes while it is down |
| How many tokens? | `cka_model_tokens_total`, by `vendor` and `direction` (`input`, `output`) |
| How many comments were posted? | `cka_comments_posted_total`, automatic and approved together. One that GitHub posted without CKA hearing of it is not counted |
| Does each connection work? | `cka_connection_up`, and `time() - cka_connection_last_success_timestamp_seconds` |
| How old is the last backup? | `time() - cka_backup_last_success_timestamp_seconds` |

Micrometer adds the usual ones for Java's memory, the database connection, web requests and the log
(`logback_events_total{level="error"}`).

## Alerts worth having

| Alert | When | For |
|---|---|---|
| CKA does not answer, or the key is wrong | `up{job="cka"} == 0` | 5 minutes |
| A meeting needs a person | `sum(cka_events_failed) > 0` | 0 minutes |
| CKA cannot count failures: its database or RabbitMQ is probably down | `up{job="cka"} == 1 unless on() cka_events_failed` | 5 minutes |
| Meetings are piling up | `sum(cka_events_waiting{step=~"summarise\|knowledge\|action"}) > 10` | 1 hour |
| CKA cannot count what waits: RabbitMQ is probably down | `up{job="cka"} == 1 unless on() cka_events_waiting` | 5 minutes |
| A connection is down | `cka_connection_up == 0` | 10 minutes |
| No good backup for over a day | `time() - cka_backup_last_success_timestamp_seconds > 93600` | 0 minutes |

## Things that look wrong and are not

- **A time of 0 means never**, so its age is over 50 years, and the alert about backups goes off. For a connection it
  means not since CKA started, because CKA keeps that in memory.
- **A connection that costs money to check starts at 0** until five minutes after CKA starts, and is then checked
  once an hour. That is why its alert waits ten minutes.
- **A counter is missing until its first event, and again after each restart.** So `increase` misses that first one.
  Meetings that failed are a number and not a counter, so their alert misses none.
- **One call to Claude can be several requests.** The library repeats a timeout, a 429 or a 5xx twice by itself, and
  counts the call once. Each request to Jev is counted. An answer that CKA cannot use has the error
  `none`, because the request worked, and the meeting is among the failed.
- **The model's name is not a label.** A person types it, and could paste a key there. The audit trail has it.
- **The backup time is 0 until `backup.sh` marks each good backup.** That script is in
  [PR 68](https://github.com/JamesTwisleton/capture-knowledge-action/pull/68), which needs this line after its last
  `mv`. Until then, leave that alert out. The end of it is for a backup made while the back end is stopped:

  ```bash
  docker exec "$backend" touch /data/db/cka.db.backed-up || echo "The backup is good, but CKA does not know of it" >&2
  ```
