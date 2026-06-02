# BrowserStack AI SDK - Java Sample Application

A Spring Boot web application demonstrating all features of the BrowserStack AI Java SDK with an interactive UI.

## Features

| Tab / Feature | What it demonstrates |
|-----|---------------------|
| **Auto-Tracing** | Zero-config LLM call tracing via ByteBuddy instrumentation (OpenAI, Anthropic, AWS Bedrock, Google Gemini, LangChain4j, Spring AI) |
| **Manual Tracing** | Programmatic Trace → Span → Generation → Event → Score hierarchy |
| **Datasets** | Create datasets, add items manually or via CSV upload, list all datasets |
| **Prompts** | Create text and chat prompts with templates and labels, compile/get-and-compile, list all |
| **Experiments** | Create experiments, run experiment runs, list experiments |
| **Evaluation** | Run evaluator metrics (answer_relevance, answer_correctness, etc.) |
| **RAG Chat** | Full RAG pipeline — ingest URLs, ask questions with retrieval-augmented generation |
| **Pinecone** | Vector-DB auto-tracing — upsert, query, search, rerank, embed via Pinecone |
| **Agents** | Tool-calling agent demo with auto-traced tool invocations |
| **Spring AI** | Spring AI `ChatModel` / `ChatClient` demos (OpenAI + Anthropic), structured output, templates, tools, multi-turn |
| **Context Propagation** | Distributed tracing across services — linking traces via baggage |
| **PII Scrubbing** | Redact emails / phones / SSNs / credit cards from inputs, outputs, and metadata before ingestion |
| **Media** | Attach media (images/files) to traces |

## Tech Stack

- **Java**: 17+
- **Spring Boot**: 3.4.3 (Web + WebFlux for SSE streaming + Thymeleaf)
- **Spring AI**: 1.0.0 (BOM-managed)
- **LangChain4j**: 1.0.0 (OpenAI) / 1.0.0-beta5 (Anthropic)
- **OpenAI Java SDK**: 4.24.1
- **Anthropic Java SDK**: 2.15.0
- **AWS SDK — Bedrock Runtime**: 2.30.30
- **Google GenAI (Gemini)**: 1.0.0
- **Pinecone Java SDK**: 6.1.0
- **JSoup**: 1.17.2 (HTML parsing for RAG)
- **ByteBuddy**: 1.15.11 (runtime instrumentation)

## Prerequisites

- Java 17+
- BrowserStack TestOps / AI SDK credentials (public + secret key, **or** a write-only key)
- OpenAI API key (for auto-tracing and RAG)
- Anthropic API key (optional, for Anthropic auto-tracing demos)
- Google Gemini API key (optional, for Gemini auto-tracing demo)
- Pinecone API key + index (optional, for the Pinecone vector-DB demo)
- AWS credentials configured in your environment (optional, for the Bedrock demo)

## Setup

### 1. Build and install the SDK locally

```bash
cd /path/to/testops-java-wrapper
./gradlew publishToMavenLocal -x test -x javadoc
```

The jar is published to:
```
~/.m2/repository/com/browserstack/browserstack-ai-sdk-java/0.1.0-alpha/browserstack-ai-sdk-java-0.1.0-alpha.jar
```

### 2. Set environment variables

Create a `.env` file in the project root (see `.env.example`). The app loads `.env`
automatically on startup, falling back to real environment variables (`System.getenv`).

```bash
# BrowserStack AI SDK credentials — use public + secret key…
AISDK_PUBLIC_KEY=pk_...
AISDK_SECRET_KEY=sk_...
# …or a write-only key instead of pk/sk
AISDK_WRITE_ONLY_KEY=...

# Optional endpoint overrides
AISDK_INGESTION_URL=...
AISDK_REST_API_URL=...

# LLM provider keys
OPENAI_API_KEY=sk-...
ANTHROPIC_API_KEY=sk-ant-...   # optional
GEMINI_API_KEY=...             # optional, for Gemini demo

# Pinecone (optional, for vector-DB demo)
PINECONE_API_KEY=pcsk_...
PINECONE_INDEX=demo-index
```

> **Note:** The SDK accepts both the `AISDK_*` and `TESTOPS_*` prefixes for credentials
> (e.g. `TESTOPS_PUBLIC_KEY` / `TESTOPS_SECRET_KEY` / `TESTOPS_WRITE_ONLY_KEY`). The
> `AISDK_*` names are recommended.

### 3. Run the application

```bash
./gradlew bootRun
```

Open [http://localhost:8080](http://localhost:8080)

### Run the plain-Java tracer (no HTTP server)

A standalone entry point (`PlainJavaTracer`) demonstrates tracing without Spring:

```bash
./gradlew runPlain                              # Create a new trace
./gradlew runPlain -Pbaggage='...'              # Link to an existing trace (context propagation)
./gradlew runPlain -PtraceName='my-service'     # Custom trace name
./gradlew runPlain -Pprompt='Hello world'       # Custom prompt
```

## How Auto-Tracing Works

The SDK uses **ByteBuddy bytecode instrumentation** to automatically trace LLM calls at runtime. Just 2 lines at startup:

```java
TestOps sdk = TestOps.fromEnv();
sdk.observe().init();  // instruments all LLM SDKs
```

This sample wires the SDK as a Spring bean and additionally passes a **PII scrubber**
that masks sensitive values before ingestion (see [PII Scrubbing](#pii-scrubbing)):

```java
@Bean
public TestOps testOps() {
    TestOps sdk = TestOps.fromEnv(PII_SCRUBBER);
    sdk.observe().init();
    return sdk;
}
```

Then use any supported LLM SDK normally — calls are auto-traced with full metadata (model, input, output, tokens, latency, finish_reason, response_id, etc.):

```java
// OpenAI — auto-traced
OpenAIClient client = OpenAIOkHttpClient.builder().apiKey(key).build();
client.chat().completions().create(params);

// Anthropic — auto-traced
AnthropicClient client = AnthropicOkHttpClient.builder().apiKey(key).build();
client.messages().create(params);

// LangChain4j — auto-traced
ChatLanguageModel model = OpenAiChatModel.builder().apiKey(key).build();
model.generate(messages);

// Spring AI — auto-traced
ChatModel chatModel = new OpenAiChatModel(api, options);
chatModel.call(prompt);
```

**Supported providers**: OpenAI, Anthropic, AWS Bedrock, Google Gemini, Spring AI, LangChain4j

### How it works under the hood

```
Your code:  client.chat().completions().create(params)
                          │
                    ByteBuddy intercepts
                          │
              ┌───────────┴───────────┐
              │  @OnMethodEnter       │
              │  startTime = now()    │
              │  capture params       │
              └───────────┬───────────┘
                          │
              ┌───────────┴───────────┐
              │  original create()    │
              │  runs normally        │
              │  (actual API call)    │
              └───────────┬───────────┘
                          │
              ┌───────────┴───────────┐
              │  @OnMethodExit        │
              │  capture result       │
              │  extract via          │
              │  reflection:          │
              │    model, input,      │
              │    output, tokens,    │
              │    metadata           │
              │  batch & send trace   │
              └───────────────────────┘
```

## Manual Tracing

```java
TraceManager tm = sdk.traceManager();

Trace trace = tm.trace(TraceBody.builder()
    .name("my-workflow")
    .input("user question")
    .userId("user-123")
    .sessionId("session-456")
    .build());

Span span = trace.span(SpanBody.builder()
    .name("processing-step")
    .input("step input")
    .build());

Generation gen = span.generation(GenerationBody.builder()
    .name("llm-call")
    .model("gpt-4o")
    .input("prompt")
    .output("response")
    .usage(Usage.builder().input(50).output(80).total(130).build())
    .build());
gen.end();

span.end(SpanBody.builder().output("step output").build());

trace.event(EventBody.builder()
    .name("important-event")
    .input("event data")
    .build());

trace.score(ScoreBody.builder()
    .name("quality")
    .value(0.95)
    .comment("High quality response")
    .build());

trace.update(TraceBody.builder().output("final output").build());
tm.flush();
```

## PII Scrubbing

The SDK accepts a `CustomScrubFn` that is applied to **every input, output, and metadata
value** before it is sent for ingestion. This sample registers a demo regex scrubber
(`SampleApp.PII_SCRUBBER`) that redacts emails, phone numbers, SSNs, and credit-card
numbers:

```java
TestOps sdk = TestOps.fromEnv(PII_SCRUBBER);   // applied to all traced data
```

Replace the demo regex with your own logic (Presidio, custom NER, etc.) in production.
Try it live on the **PII** tab (`/pii-demo`).

## Context Propagation

Traces can be linked across process / service boundaries by passing **baggage** between
services. The `ContextPropagationController` exposes several test scenarios
(`/test1`…`/test5`) showing how a trace started in one service is continued in another.

See [`docs/context-propagation.md`](docs/context-propagation.md) for the full walkthrough.

## RAG (Retrieval-Augmented Generation)

The RAG feature demonstrates both manual and auto tracing working together:

```
Ingest URL:    fetch (JSoup) → chunk (500 chars) → embed (OpenAI) → store in memory
Ask Question:  embed query → cosine similarity search → generate answer (OpenAI)
```

**Manual traces** capture: fetch-url span, chunk-text span, embed span + generation, retrieve-context span, generate-answer span + generation, events

**Auto traces** capture: all OpenAI API calls (embeddings + chat completions) automatically via ByteBuddy

### RAG Endpoints

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/rag/ingest` | Fetch URL content, chunk, embed, store |
| POST | `/rag/ask` | Ask a question about ingested content |
| GET | `/rag/session-info` | Get session status (URLs, chunk count) |
| POST | `/rag/clear` | Clear session data |

## Pinecone (Vector DB)

The Pinecone demo (`/pinecone`) shows auto-traced vector-DB operations — upsert, query,
semantic search, reranking, and embedding. Requires `PINECONE_API_KEY` and
`PINECONE_INDEX`.

## Datasets CRUD

```java
// Create
DatasetResponse ds = sdk.datasets().create("my-dataset", "description");

// Add items
sdk.datasets().createItems("my-dataset", List.of(
    CreateDatasetItemRequest.builder()
        .input("What is 2+2?")
        .expectedOutput("4")
        .build()
));

// Upload CSV
sdk.datasets().createItemsFromCsv("my-dataset", "/path/to/data.csv");

// List
ListDatasetsResponse list = sdk.datasets().list();
```

## Prompts CRUD

```java
// Create text prompt
PromptResponse p = sdk.prompts().createText(
    "my-prompt",
    "Answer: {{input}}",
    List.of("production", "latest")
);

// Create chat prompt
sdk.prompts().createChat("my-chat-prompt", List.of(
    Map.of("role", "system", "content", "You are helpful"),
    Map.of("role", "user", "content", "{{question}}")
), List.of("latest"));

// Compile a prompt with variables / fetch-and-compile in one call
// (see /prompts/compile-text, /prompts/compile-chat, /prompts/get-and-compile)

// List
ListPromptsResponse list = sdk.prompts().list();
```

## Experiments

```java
// Create
ExperimentResponse exp = sdk.experiments().create(
    CreateExperimentRequest.builder()
        .name("my-experiment")
        .promptId("prompt-id")
        .datasetId("dataset-id")
        .evaluatorListId("evaluator-list-id")
        .build()
);

// Run
ExperimentRunResponse run = sdk.experimentRuns().create(
    CreateExperimentRunRequest.builder()
        .experimentId(exp.getId())
        .build()
);

// List
ListExperimentsResponse list = sdk.experiments().list();
```

## Evaluation Execution

```java
EvaluationExecutionResponse resp = sdk.evaluationExecution().evaluate(
    EvaluationExecutionRequest.builder()
        .evaluators(List.of(
            EvaluatorSpec.builder()
                .metricName("answer_relevance")
                .build()
        ))
        .data(EvaluationData.builder()
            .input("What is the capital of France?")
            .output("The capital of France is Paris.")
            .expectedOutput("Paris")
            .build())
        .build()
);

// score: 1.0, reasoning: "..."
```

## Project Structure

```
src/main/java/com/browserstack/sample/
    SampleApp.java                      -- Spring Boot entry point, SDK bean, .env loader, PII scrubber
    DemoController.java                 -- Core endpoints (auto-trace, manual-trace, PII, datasets, prompts, media, experiments, eval)
    RagController.java                  -- RAG endpoints (ingest, ask, session, clear)
    PineconeController.java             -- Pinecone vector-DB endpoints
    PineconeService.java                -- Pinecone client + operations
    AgentController.java                -- Tool-calling agent endpoints
    AgentTools.java                     -- Tool definitions used by the agent
    SpringAIController.java             -- Spring AI ChatModel / ChatClient demos
    ContextPropagationController.java   -- Distributed-tracing / baggage test scenarios
    PlainJavaTracer.java                -- Standalone (non-Spring) tracing entry point (./gradlew runPlain)

src/main/resources/
    templates/index.html       -- Single-page UI (auto/manual trace, datasets, prompts, experiments, eval, RAG, agents)
    templates/pinecone.html    -- Pinecone demo page
    templates/pii-demo.html    -- PII scrubbing demo page
    application.properties     -- Server config

docs/
    context-propagation.md     -- Distributed context-propagation guide
```

## SDK Dependency

This sample uses the SDK from mavenLocal:

```gradle
repositories {
    mavenCentral()
    mavenLocal()
    maven { url 'https://repo.spring.io/milestone' }
}

dependencies {
    implementation 'com.browserstack:browserstack-ai-sdk-java:0.1.0-alpha'
    // SDK runtime deps (required because the SDK is linked via mavenLocal)
    runtimeOnly 'net.bytebuddy:byte-buddy:1.15.11'
    runtimeOnly 'net.bytebuddy:byte-buddy-agent:1.15.11'
}
```

Jar location after `publishToMavenLocal`:
```
~/.m2/repository/com/browserstack/browserstack-ai-sdk-java/0.1.0-alpha/browserstack-ai-sdk-java-0.1.0-alpha.jar
```

## All API Endpoints

### Core (`DemoController`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| GET | `/` | Single-page UI |
| GET | `/health` | Health check |
| POST | `/f8/chat` | Chat demo |
| POST | `/auto-trace/openai` | Auto-traced OpenAI call |
| POST | `/auto-trace/anthropic` | Auto-traced Anthropic call |
| POST | `/auto-trace/langchain4j` | Auto-traced LangChain4j + OpenAI |
| POST | `/auto-trace/langchain4j-anthropic` | Auto-traced LangChain4j + Anthropic |
| POST | `/auto-trace/bedrock` | Auto-traced AWS Bedrock (Claude via Converse API) |
| POST | `/auto-trace/gemini` | Auto-traced Google Gemini |
| POST | `/auto-trace/springai` | Auto-traced Spring AI + OpenAI |
| POST | `/manual-trace` | Manual tracing demo |
| GET / POST | `/pii-demo` | PII scrubbing demo page / run |
| POST | `/datasets/create` | Create a dataset |
| POST | `/datasets/add-items` | Add items to dataset |
| POST | `/datasets/upload-csv` | Upload CSV to dataset |
| GET | `/datasets/list` | List all datasets |
| POST | `/prompts/create-text` | Create text prompt |
| POST | `/prompts/create-chat` | Create chat prompt |
| POST | `/prompts/compile-text` | Compile a text prompt with variables |
| POST | `/prompts/compile-chat` | Compile a chat prompt with variables |
| POST | `/prompts/get-and-compile` | Fetch a prompt and compile in one call |
| POST | `/media/from-text` | Create media from text |
| POST | `/media/upload` | Upload a media file |
| POST | `/media/trace-with-media` | Attach media to a trace |
| POST | `/experiments/create` | Create experiment |
| POST | `/experiments/run` | Run an experiment |
| GET | `/experiments/list` | List experiments |
| GET | `/evaluator-lists/list` | List evaluator lists |
| POST | `/eval/execute` | Execute evaluation |

### RAG (`RagController`, base `/rag`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/rag/ingest` | Ingest URL for RAG |
| POST | `/rag/ask` | Ask question (RAG) |
| GET | `/rag/session-info` | RAG session info |
| POST | `/rag/clear` | Clear RAG session |

### Pinecone (`PineconeController`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| GET | `/pinecone` | Pinecone demo page |
| POST | `/pinecone/upsert` | Upsert vectors |
| POST | `/pinecone/upsertRecords` | Upsert records (auto-embedded) |
| POST | `/pinecone/query` | Query by vector |
| POST | `/pinecone/search` | Semantic search |
| POST | `/pinecone/embed` | Embed text |
| POST | `/pinecone/rerank` | Rerank results |

### Agents (`AgentController`, base `/agent`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/agent/chat` | Tool-calling agent chat |
| GET | `/agent/tools` | List available agent tools |

### Spring AI (`SpringAIController`, base `/spring-ai`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/spring-ai/chat/openai` | ChatModel — OpenAI |
| POST | `/spring-ai/chat/anthropic` | ChatModel — Anthropic |
| POST | `/spring-ai/chatclient/openai` | ChatClient — OpenAI |
| POST | `/spring-ai/chatclient/anthropic` | ChatClient — Anthropic |
| POST | `/spring-ai/structured` | Structured output |
| POST | `/spring-ai/template` | Prompt template |
| POST | `/spring-ai/tools` | Tool calling |
| POST | `/spring-ai/multi-turn` | Multi-turn conversation |

### Context Propagation (`ContextPropagationController`)

| Method | Endpoint | Description |
|--------|----------|-------------|
| POST | `/test1/service-a`, `/test1/service-b` | Scenario 1 — cross-service trace linking |
| POST | `/test2/service-a`, `/test2/service-b` | Scenario 2 |
| POST | `/test3/service-a` | Scenario 3 |
| POST | `/test4/trigger`, `/test4/service-b` | Scenario 4 |
| POST | `/test5/trigger` | Scenario 5 |

See [`docs/context-propagation.md`](docs/context-propagation.md) for details.
