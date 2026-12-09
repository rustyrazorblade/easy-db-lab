# Event System

## Purpose

Structured event bus for all user-facing output, with pluggable output destinations.
## Requirements
### Requirement: Structured Domain Events

The system MUST emit structured events containing: event type, timestamp, and command name (when available). Event constructors MUST carry only structured domain data fields — never pre-formatted display strings. The `toDisplayString()` method constructs human-readable output internally from those data fields.

#### Scenario: Event carries typed domain fields

- **GIVEN** a command that produces output
- **WHEN** it emits an event
- **THEN** the event carries domain-specific typed fields (e.g., host name, resource ID, count) rather than a pre-formatted string.

#### Scenario: Display string built from data fields

- **GIVEN** a concrete event type
- **WHEN** it is rendered for console display
- **THEN** `toDisplayString()` constructs the human-readable text from its structured data fields.

#### Scenario: Fieldless events use singleton form

- **GIVEN** an event with no meaningful data fields
- **WHEN** it is defined
- **THEN** it uses a singleton object form rather than carrying empty or dummy fields.

### Requirement: Event Type Hierarchy

Events MUST be organized into domain-specific groups, enabling consumers to filter by domain prefix or match on specific event types. Types follow the pattern `<Domain>.<Action>` (e.g., `Cassandra.Starting`, `K3s.ClusterStarted`).

#### Scenario: Filter events by domain prefix

- **GIVEN** a consumer interested only in Cassandra events
- **WHEN** it filters by the `Cassandra.*` prefix
- **THEN** only Cassandra-related events match.

#### Scenario: New domain added to hierarchy

- **GIVEN** a new feature area
- **WHEN** events are needed
- **THEN** a new domain interface is added to the sealed hierarchy.

### Requirement: Target-owned events

A target module's own events MUST implement `Event.Provider`, the one open member of the sealed hierarchy, and MUST be registered in that target plugin's serializers under `polymorphic(Event::class)`. The neutral module MUST NOT name them. A serial name MUST be held by one owner only: the target registry MUST fail at load, naming both owners and the name, when two plugins register one serial name, or when a plugin registers the serial name of a neutral event. An event class MUST have one serial name: the registry MUST fail at load, naming both owners and the class, when two plugins register one class, or when a plugin registers a neutral event's class under any name.

#### Scenario: A target's event goes over the wire

- **GIVEN** a target plugin that registers an `Event.Provider` class
- **WHEN** the event is emitted with Redis configured
- **THEN** it is written under its serial name, and the registry's `EventJson` reads it back equal.

#### Scenario: An unregistered target event is refused

- **GIVEN** an `EventJson` built without the plugin's serializers
- **WHEN** it writes the plugin's event
- **THEN** the write fails, naming the event class.

### Requirement: Backward-Compatible Console Output

The system MUST preserve existing console output behavior. The migration to structured events is transparent to CLI users.

#### Scenario: Terminal output unchanged after migration

- **GIVEN** a user runs any command
- **WHEN** events are emitted
- **THEN** terminal output appears identical to pre-migration behavior.

#### Scenario: Console-only produces no destination errors

- **GIVEN** no external output destinations are configured
- **WHEN** commands run
- **THEN** only console output is produced with no errors about missing destinations.

### Requirement: Multiple Output Destinations

The system MUST support multiple simultaneous output destinations via fan-out. Adding a new destination requires no changes to event-emitting code.  The destinations are the console and, when it is configured, Redis.

#### Scenario: All configured destinations receive the event

- **GIVEN** console and Redis destinations are both configured
- **WHEN** an event is emitted
- **THEN** both destinations receive the event.

#### Scenario: Only configured destination receives the event

- **GIVEN** only console is configured
- **WHEN** an event is emitted
- **THEN** only console output is produced.

### Requirement: Redis Pub/Sub Destination

The system MUST support publishing events to a Redis pub/sub channel using the Jedis client library, configured via environment variable.  The tool MUST check Redis at startup and fail fast when it does not answer.  After startup, Redis publishing is best effort for every command: a failed publish is logged and the event dropped, and the command keeps running.

#### Scenario: Publish events to configured Redis channel

- **GIVEN** `EASY_DB_LAB_REDIS_URL` is set (format: `redis://host:port/channel`)
- **WHEN** the tool starts
- **THEN** the tool connects using Jedis and publishes events to the specified Redis channel.

#### Scenario: Subscriber receives JSON envelopes

- **GIVEN** a Redis subscriber listening on the channel
- **WHEN** commands run
- **THEN** the subscriber receives structured event envelopes as JSON.

#### Scenario: Fail fast when Redis unavailable

- **GIVEN** Redis is unavailable at startup
- **WHEN** the environment variable is set
- **THEN** the tool exits non-zero before any command runs
- **AND** the message names `EASY_DB_LAB_REDIS_URL` and the URL that failed.

#### Scenario: Redis lost while a command runs

- **GIVEN** `EASY_DB_LAB_REDIS_URL` is set and Redis answered at startup
- **WHEN** Redis is lost while any command runs
- **THEN** the command keeps running
- **AND** each event it could not publish is logged and dropped.

#### Scenario: Default channel when URL has no path

- **GIVEN** the Redis URL has no path component
- **WHEN** the tool starts
- **THEN** the system uses the default channel from Constants.

### Requirement: Wire Format Serialization

Events MUST be serializable to a JSON wire format suitable for cross-system consumption. The wire format uses a `type` discriminator field for polymorphic deserialization. Every writer and reader of the wire format MUST use one `EventJson`, built from the target registry's merged serializers, so a target's own events are read and written like the neutral ones; there is no static encoder.

#### Scenario: Envelope serializes with discriminator

- **GIVEN** an event envelope
- **WHEN** it is serialized
- **THEN** the JSON contains `timestamp`, optional `commandName`, and a nested `event` object with a `type` discriminator and domain-specific fields.

#### Scenario: Deserialization reconstructs typed fields

- **GIVEN** serialized event JSON
- **WHEN** a consumer deserializes it
- **THEN** the event can be reconstructed with all typed fields intact.

#### Scenario: No display strings in wire format

- **GIVEN** an event
- **WHEN** it is serialized
- **THEN** no `message`, `text`, or `displayString` field appears in the wire format — only structured data fields.

### Requirement: Command Context Tracking

The system MUST track which command is currently executing and include this in event metadata. Nested command execution (e.g., `init` calling `up`) MUST reflect the innermost command.

#### Scenario: Nested command reflects innermost

- **GIVEN** a user runs `init` which internally calls `up`
- **WHEN** events are emitted during `up`
- **THEN** the `commandName` metadata reads `up`.

#### Scenario: Command context restored on return

- **GIVEN** `up` completes and control returns to `init`
- **WHEN** events are emitted
- **THEN** the `commandName` metadata reads `init`.

### Requirement: No Generic Event Types in Production

`Event.Message` and `Event.Error` generic types exist only for test convenience. All production output MUST use domain-specific typed events with structured data fields.

#### Scenario: Developers use domain-specific event types

- **GIVEN** a command needs to emit output
- **WHEN** the developer writes the emit call
- **THEN** they use a domain-specific event type, not `Event.Message` or `Event.Error`.

### Requirement: Metric samples go to Redis only

`Metrics.Sample` events SHALL be published to the Redis channel directly, not through the event bus.  They SHALL never reach the console.  Each one SHALL use the same JSON event envelope as every other event on the channel.  A sample that cannot be published SHALL be dropped, not queued.

#### Scenario: Sample is not printed
- **WHEN** `metrics stream` publishes a `Metrics.Sample`
- **THEN** a Redis subscriber on the channel receives it as an event envelope
- **AND** the terminal does not show it

#### Scenario: Health events still use the bus
- **WHEN** a streamed metric starts failing
- **THEN** the `Metrics.MetricFailing` event reaches the console and the Redis channel

### Requirement: Raw output and command chatter are not events

The event hierarchy MUST NOT hold an event type whose purpose is to carry raw output text (the output of a command run on a cluster node, CQL query rows, log query lines, a stress job's output or a pod's logs), to format that text (a header or separator around it), or to announce that a remote command is executing or a file is uploading.  Such output MUST be printed as plain text: node and pod lines tagged with their source (see `node-output`), the rest with `println`.  Events MUST be kept for facts an external system needs, such as a node being ready or failing, or an attempt left running.

#### Scenario: No SSH output events
- **WHEN** the event hierarchy is listed
- **THEN** it holds no `Ssh.CommandOutput`, `Ssh.ExecutingCommand`, `Ssh.ExecutingHiddenCommand`, `Ssh.UploadingFile`, `Ssh.UploadingDirectory`, `Cassandra.NodetoolOutput`, `Cassandra.PatchOutput`, `Cassandra.PatchStderr`, `Cassandra.CqlQueryOutput`, `Logs.QueryResults`, `Stress.CommandOutput`, `Stress.PodLogOutput`, `Stress.PodLogHeader`, `Stress.PodLogsEmpty` or `Stress.PodLogSeparator`

#### Scenario: Node facts stay events
- **GIVEN** `EASY_DB_LAB_REDIS_URL` is set
- **WHEN** one node of an `up` becomes Ready and another fails
- **THEN** the Redis channel receives `Provision.NodeReady` and `Provision.NodeFailed`, each naming its node

#### Scenario: An abandoned attempt is an event
- **WHEN** a bring-up attempt does not stop within the grace after its interrupt
- **THEN** the bus receives `Provision.AttemptAbandoned` with the node, the step, the attempt number and the grace in milliseconds

### Requirement: An event can stay off the console

An event type MUST be able to declare that the console does not print it.  Every other destination MUST still receive it.  This is for events that come in high volume and exist for subscribers, such as a node's step start and completion.  An error event MUST always be printed.

#### Scenario: A console-hidden event reaches Redis only
- **GIVEN** console and Redis destinations are both configured
- **WHEN** an event that declares it stays off the console is emitted
- **THEN** Redis receives it and the console prints nothing for it

#### Scenario: Events print by default
- **WHEN** an event that declares nothing about the console is emitted
- **THEN** the console prints it, as before

## Data Contract: Event Envelope

Every message on the Redis channel (and in MCP structured output) is a JSON `EventEnvelope`:

```json
{
  "timestamp": "2026-02-23T10:15:30.123Z",
  "commandName": "cassandra start",
  "event": {
    "type": "Cassandra.Starting",
    "host": "cassandra0"
  }
}
```

| Field | Type | Required | Description |
|-------|------|----------|-------------|
| timestamp | string (ISO-8601) | yes | When the event was emitted |
| commandName | string | no | Innermost executing CLI command (null for system events) |
| event | object | yes | Domain event with `type` discriminator + domain-specific fields |

### Consumer Guidelines

1. Match on `event.type` prefix for domain filtering (e.g., all Cassandra events start with `Cassandra.`).
2. Ignore unknown fields — new event types and fields may be added.
3. Use the `event.type` field as the polymorphic discriminator for typed deserialization.
4. Events do NOT contain a `message` or `displayString` field. Consumers use domain-specific fields directly.

## Success Criteria

- All existing CLI commands produce identical user-visible output after migration (100% backward compatibility).
- External systems can receive events within 100ms of emission when Redis is healthy.
- System fails fast at startup if Redis is configured but unavailable.
- Adding a new output destination requires no changes to event-emitting code.
- Events can be parsed by external systems without knowledge of internal implementation details.
- Zero production usage of `Event.Message` or `Event.Error` generic types.
- No event type uses a passthrough `message: String` constructor field where `toDisplayString()` simply returns that field.

## Assumptions

- Redis channel name is part of the connection string configuration, not hardcoded.
- Events are serialized to JSON (standard, language-agnostic format).
- Redis publishing is non-blocking; CLI responsiveness takes priority over guaranteed delivery.
- Redis failures are logged but do not prevent normal operation.
