<div align="center">
  <h2>VideoMind-AI</h2>
  <p>Goal-driven analysis of long-form videos, with timestamped evidence.</p>
</div>

VideoMind-AI is a full-stack video analysis platform built primarily through AI-assisted development. It combines speech transcription, on-screen text extraction, and hybrid retrieval to generate structured findings based on a user's analysis goal.

The application uses a controlled **Planner–Executor–Critic workflow** for evidence-grounded generation and revision. Backend code orchestrates preprocessing, retrieval, validation, and recovery; the Executor generates findings from the supplied evidence. This is a bounded multi-step LLM workflow, rather than an autonomous agent that independently chooses and calls arbitrary tools.

## What You Can Do

- **Provide a video:** Upload a local file with resumable transfers or import a supported public video URL.
- **Set an analysis goal:** Request study notes, meeting decisions, action items, or findings about a particular topic. These are example use cases, not claims of customer adoption.
- **Inspect the evidence:** Read structured findings with timestamps and source excerpts, and return to the original material to check the result.
- **Follow progress and refine results:** Receive task-stage updates through SSE and submit feedback for revision.

## How It Works

```text
Local video / supported URL + analysis goal
                    |
          Video ingestion and preprocessing
          ASR transcription + key-frame OCR
                    |
          Timestamped VideoContext
                    |
          Five-minute content windows
          Summaries + keywords + embeddings
                    |
          Hybrid retrieval of relevant evidence
                    |
          Planner -> Executor -> Critic
          Rule-based evidence checks + LLM critique
                    |
          Bounded revision / targeted additional retrieval
                    |
          Structured findings + timestamped evidence
```

For supported URL imports, the backend first attempts to retrieve available subtitles. Subtitle-first imports create text context without downloading the full video; visual analysis requires preparing the full video separately. If subtitle lookup succeeds but yields no usable captions, the backend downloads the video for regular processing. Subtitle lookup errors currently fail the import rather than automatically triggering that fallback.

## AI-Assisted Development

AI coding tools were used as the primary implementation aid, with requirements and verification guiding each iteration:

1. **Define scoped tasks.** Break the application into modules such as upload, processing status, transcription, retrieval, and result presentation.
2. **Provide implementation context.** Supply API endpoints, request/response schemas, relevant code, technology constraints, and expected interactions. In particular, frontend generation follows the backend API contracts.
3. **Generate and integrate incrementally.** Work on individual modules, then check their interfaces and behavior together instead of accepting a single generated application as complete.
4. **Review and debug.** Inspect generated changes for API compatibility, exception handling, and workflow correctness; use specific errors and observed integration behavior to guide fixes.
5. **Validate changes.** Use regression tests, production builds, pull requests, and CI checks. AI-generated code and LLM-generated findings have separate validation paths.

A concrete Codex-assisted iteration added upload-size and per-chunk checksum validation, coordinated upload/merge concurrency, and hardened evidence matching so negative signs and decimal points are preserved. Regression coverage checks failure and retry paths as well as successful behavior. See [the implementation and validation history](https://github.com/aliaaa-hu/VideoMind-AI/pull/1).

## Core Capabilities

### Multimodal Content Extraction

- **Speech and on-screen text:** FFmpeg splits audio into 60-second chunks for ASR and extracts scene-change key frames, supplemented by 30-second interval sampling. OCR extracts text from those frames; this does not imply general visual understanding of every diagram or action.
- **Parallel processing:** ASR and OCR use independent bounded thread pools. Difference hashing reduces adjacent near-duplicate frames. If one extraction branch fails, the other can still provide usable context.
- **Timestamp alignment:** Transcripts, OCR text, and frame references are organized into timestamped `VideoSegment` records.

### Retrieval and Controlled Generation

- **Hybrid retrieval:** The system groups video segments into five-minute content windows and builds summaries, keywords, and embeddings. Keyword matching and Qdrant vector search rank relevant source material. This is content segmentation, not a job that runs every five minutes.
- **Fallback retrieval:** If Qdrant is unavailable, ranking can use locally available vectors and keyword matches. If query embeddings are unavailable, retrieval falls back to keyword signals.
- **Planner–Executor–Critic:** The Planner decomposes the analysis goal, the Executor generates structured findings from retrieved evidence, and the Critic reviews goal coverage and semantic support.
- **Rule-based evidence validation:** Java checks timestamp coverage, recognized ASR/OCR source labels, quote presence in the declared source, and claim-to-evidence links. It preserves signs and decimal punctuation during matching. These checks establish source correspondence, not semantic correctness on their own.
- **Bounded revision:** Critique can lead to replanning, targeted additional retrieval, or rewriting. The default maximum is two rounds, configurable through `AGENT_MAX_ROUNDS`, with duration and estimated-token budgets; cost limits require configured prices and an enabled cost budget.
- **Analysis modes:** Goals can route to general, learning, review, or creation modes, with general mode as the fallback.

### Reliable Processing and Recovery

- **Resumable upload:** The client sends 5 MiB chunks. Redis Hash metadata identifies the upload session and owner, Redis Set members track completed indexes, and MinIO stores chunk bytes. Resume reuses the upload ID and sends missing chunks.
- **Asynchronous analysis:** RocketMQ moves long-running analysis out of request handling. Redis task state and Redisson locks coordinate duplicate work by content fingerprint, analysis goal, and mode.
- **Request controls:** Per-user and global rate limits constrain incoming AI work; transient ASR and model failures use bounded retries with backoff.
- **Checkpoint recovery:** MySQL stores durable recovery data while Redis provides hot cache for video context, chunks, plans, execution, critique, and results.
- **Progress and failure handling:** SSE delivers task-stage updates. Failed analysis messages can be recorded and republished through an administrative endpoint.

## Technology Stack

| Layer | Technologies |
| --- | --- |
| Frontend | JavaScript, Vue 3, Vite, SSE, Marked |
| Backend | Java 21, Spring Boot 3.5.9, Undertow, MyBatis-Plus |
| AI and media | LangChain4j, DeepSeek, TeleSpeechASR, BGE-M3, FFmpeg, Tesseract |
| Retrieval and storage | Qdrant, MySQL 8, MinIO |
| Coordination and messaging | Redis 7.4, Redisson, RocketMQ 5.3.4 |
| Local infrastructure | Docker Compose |

## Run Locally

### Prerequisites

- **JDK 21** — Required for the backend runtime.
- **Node.js 22** — Required for the Vue and Vite frontend.
- **Docker Compose v2** — Starts MySQL, Redis, MinIO, Qdrant, and RocketMQ.
- **FFmpeg** — Must be available on your `PATH` for audio segmentation and key-frame extraction.
- **Tesseract** — Required for key-frame OCR; `eng` is recommended and `chi_sim` is optional.
- **yt-dlp** — Optional; required only when importing online video URLs.
  
### 1. Create local configuration

```bash
cp .env.example .env
```

Replace the example passwords for MySQL, Redis, MinIO, and Qdrant. Set `SILICONFLOW_API_KEY` to enable transcription, embeddings, and AI analysis. Keep secrets in local `.env`; never commit it.

### 2. Start infrastructure

```bash
./scripts/dev-up.sh
```

The script validates the local environment and waits for MySQL, Redis, MinIO, Qdrant, and RocketMQ. Infrastructure listens only on `127.0.0.1` by default.

### 3. Start the backend

```bash
set -a
source .env
set +a

cd server
./mvnw spring-boot:run
```

Verify the backend:

```bash
curl http://localhost:9090/health
```

The expected response is `{"code":0,"message":"success","data":"UP"}`.

### 4. Start the frontend

```bash
set -a
source .env
set +a

cd client
npm ci
npm run dev
```

Open `http://localhost:5173`. During development, Vite proxies requests to the backend. To view the built-in UI demo without the backend, open `http://localhost:5173/?demo`.

### Troubleshooting

| Issue | Resolution |
| :--- | :--- |
| Backend cannot connect to MySQL or Redis | Run `docker compose --env-file .env ps`, confirm services are healthy, and verify passwords in `.env`. |
| Browser cannot reach the backend | Visit `/health`, then check `VITE_DEV_PROXY_TARGET` or `VITE_API_BASE_URL`. |
| Video processing reports a missing command | Confirm `ffmpeg` and `tesseract` are available on `PATH`; configure `FFMPEG_DIR` or `OCR_COMMAND` if needed. |
| AI request returns 401 | Check `SILICONFLOW_API_KEY` and restart the backend. |

Stop local infrastructure:

```bash
docker compose --env-file .env down
```

## Testing and Evaluation

### Code Validation

Run the backend tests from `server/`:

```bash
./mvnw test
```

Run the frontend tests and production build from `client/`:

```bash
npm test
npm run build
```

GitHub Actions runs backend and frontend checks on pushes and pull requests. The upload/evidence reliability iteration passed 15 backend tests, 5 frontend tests, and the frontend production build. That is a historical code-validation result, not a video-analysis accuracy benchmark.

Regression cases include chunk-size and SHA-256 mismatch rejection, duplicate-chunk handling, upload/merge lock conflicts, storage failure without falsely acknowledging progress, resume behavior, and invalid evidence sources or numeric quotes. Backend dependency mocks do not substitute for distributed Redis/MinIO integration or load testing.

### Video Quality Evaluation

The repository contains four predefined text-context fixtures in `server/src/main/resources/evaluation/golden-video-tasks.json`. They exercise downstream analysis using supplied transcript/OCR text; they are not four real video processing runs.

A measured end-to-end evaluation on 5–10 real videos is pending. No video-level accuracy, human-reviewed claim support rate, or processing-time benchmark is currently reported. Automated quote matching and Critic approval should not be presented as human-verified factual accuracy.

## Implementation Notes and Limitations

- **Upload integrity:** New clients declare `totalBytes`, enabling chunk-length, index-range, and merged-size checks. Web Crypto generates per-chunk SHA-256 on HTTPS or localhost; the backend verifies supplied checksums. Size metadata and checksums remain optional for older clients. These checks do not authenticate the uploader or provide whole-file client/server hash comparison.
- **Upload concurrency:** Redis-backed read/write session locks allow different chunks to upload in parallel while excluding merge operations. Per-chunk locks and completed-index checks protect acknowledged chunks. Transient lock conflicts return HTTP 409 for bounded client retries. Deploy frontend and backend together; old sessions do not gain size metadata retroactively.
- **Merge strategy:** The backend reads chunks into a local temporary file and uploads the merged result to MinIO. It does not currently use S3 multipart completion for this operation.
- **Recovery boundaries:** Redis, MySQL, and MinIO do not share a transaction. Abandoned-chunk cleanup, recovery of upload progress after Redis data loss, and reconciliation of object storage with database completion remain open work.
- **Analysis boundaries:** Retrieval is scoped to an individual video. OCR extracts text, and ASR quality depends on audio and model behavior. An LLM Critic can share blind spots with the generator; evidence presence alone does not establish that a conclusion follows from it.

## Directory Structure

```text
VideoMind-AI
├── client/              # Vue workspace and frontend tests
├── server/              # Spring Boot API, analysis workflow, and backend tests
├── rocketmq/            # Broker configuration
├── docker-compose.yml   # Local infrastructure orchestration
└── .env.example         # Local configuration template
```

## License

See [LICENSE](LICENSE).
