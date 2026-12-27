# Temporal Metrics Catalog

Every Temporal server pod (frontend, history, matching and worker) serves Prometheus text on port 9090, from the server's own metrics library (`timerType: histogram`).  The collector on the pod's node finds the pods by Kubernetes pod discovery and scrapes them on the pod IP.  Every series carries `job=<instance name>`, `instance=<pod name>`, `type=<service>` and `cluster=<cluster name>-<cluster id>`.

This list matches `metrics-catalog.json`, exported with `bin/export-workload-metrics temporal-cassandra` from a live instance (Server 1.33.0, chart 1.10.0) on the reserved Cassandra target with OpenSearch visibility, under a light load of started, timed-out and terminated workflows.  It holds 468 names from 13,306 series.

Series per service in that export:

| Service (`type`) | Series |
|------------------|--------|
| history | 5,477 |
| matching | 3,713 |
| frontend | 2,449 |
| worker | 1,627 |
| (scrape series, no `type`) | 40 |

Names are as stored in Mimir.  Counters carry a `_total` suffix.  Histograms have `_bucket`, `_count` and `_sum` series.

Some series appear only after their event happens: for example `workflow_timeout_total` after the first workflow timeout, and the `service_error_with_type_total` and `persistence_error_with_type_total` series for each error type.  A metric that is absent from Mimir is not a scrape failure.

The store changes a few names:

- A SQL (PostgreSQL) persistence store adds `persistence_sql_idle_conn`, `persistence_sql_in_use`, `persistence_sql_max_open_conn` and `persistence_sql_open_conn`, and has no `cassandra_init_session_latency_*`.
- OpenSearch visibility adds the `elasticsearch_bulk_processor_*` metrics.  SQL visibility does not have them.

---

## Service RPCs

Requests, errors and latency of each server's gRPC handlers (frontend, history, matching), and their connections.

| Metric | Type | Labels |
|--------|------|--------|
| `service_authorization_latency_bucket` `service_authorization_latency_count` `service_authorization_latency_sum` | histogram | `namespace`, `operation`, `type` |
| `service_dial_latency_bucket` `service_dial_latency_count` `service_dial_latency_sum` | histogram | `type` |
| `service_dial_success_total` | counter | `type` |
| `service_error_with_type_total` | counter | `error_type`, `namespace`, `operation`, `type` |
| `service_grpc_conn_accepted_total` | counter | `type` |
| `service_grpc_conn_active` | gauge | `type` |
| `service_grpc_conn_closed_total` | counter | `type` |
| `service_latency_bucket` `service_latency_count` `service_latency_sum` | histogram | `namespace`, `operation`, `type` |
| `service_latency_nouserlatency_bucket` `service_latency_nouserlatency_count` `service_latency_nouserlatency_sum` | histogram | `namespace`, `operation`, `type` |
| `service_latency_userlatency_bucket` `service_latency_userlatency_count` `service_latency_userlatency_sum` | histogram | `namespace`, `operation`, `type` |
| `service_pending_requests` | gauge | `namespace`, `operation`, `type` |
| `service_requests_total` | counter | `namespace`, `operation`, `type` |

## Persistence

Calls to the persistence store (Cassandra or SQL), and the visibility store as Temporal sees it.

| Metric | Type | Labels |
|--------|------|--------|
| `cassandra_init_session_latency_bucket` `cassandra_init_session_latency_count` `cassandra_init_session_latency_sum` | histogram | `type` |
| `persistence_error_with_type_total` | counter | `error_type`, `namespace`, `operation`, `type` |
| `persistence_latency_bucket` `persistence_latency_count` `persistence_latency_sum` | histogram | `namespace`, `operation`, `type` |
| `persistence_requests_total` | counter | `namespace`, `operation`, `type` |
| `persistence_shard_rps_bucket` `persistence_shard_rps_count` `persistence_shard_rps_sum` | histogram | `type` |
| `visibility_list_workflows_query_length_bucket` `visibility_list_workflows_query_length_count` `visibility_list_workflows_query_length_sum` | histogram | `namespace`, `operation`, `type` |
| `visibility_persistence_latency_bucket` `visibility_persistence_latency_count` `visibility_persistence_latency_sum` | histogram | `operation`, `type`, `visibility_index_name`, `visibility_plugin_name` |
| `visibility_persistence_requests_total` | counter | `operation`, `type`, `visibility_index_name`, `visibility_plugin_name` |

## OpenSearch visibility

The bulk processor that writes visibility records to OpenSearch.  Present only with OpenSearch visibility.

| Metric | Type | Labels |
|--------|------|--------|
| `elasticsearch_bulk_processor_bulk_request_took_latency_bucket` `elasticsearch_bulk_processor_bulk_request_took_latency_count` `elasticsearch_bulk_processor_bulk_request_took_latency_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_bulk_size_bucket` `elasticsearch_bulk_processor_bulk_size_count` `elasticsearch_bulk_processor_bulk_size_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_commit_latency_bucket` `elasticsearch_bulk_processor_commit_latency_count` `elasticsearch_bulk_processor_commit_latency_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_queued_requests_bucket` `elasticsearch_bulk_processor_queued_requests_count` `elasticsearch_bulk_processor_queued_requests_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_request_latency_bucket` `elasticsearch_bulk_processor_request_latency_count` `elasticsearch_bulk_processor_request_latency_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_requests_total` | counter | `operation`, `type` |
| `elasticsearch_bulk_processor_wait_add_latency_bucket` `elasticsearch_bulk_processor_wait_add_latency_count` `elasticsearch_bulk_processor_wait_add_latency_sum` | histogram | `operation`, `type` |
| `elasticsearch_bulk_processor_wait_start_latency_bucket` `elasticsearch_bulk_processor_wait_start_latency_count` `elasticsearch_bulk_processor_wait_start_latency_sum` | histogram | `operation`, `type` |

## Workflows and activities

Workflow and activity outcomes and latencies, and the sizes and counts of workflow state.

| Metric | Type | Labels |
|--------|------|--------|
| `action_total` | counter | `action_type`, `namespace`, `operation`, `type` |
| `activity_eager_execution_total` | counter | `namespace`, `operation`, `task_type`, `taskqueue`, `type` |
| `activity_end_to_end_latency_bucket` `activity_end_to_end_latency_count` `activity_end_to_end_latency_sum` | histogram | `activityType`, `namespace`, `operation`, `taskqueue`, `type`, `versioning_behavior`, `workflowType` |
| `activity_info_count_bucket` `activity_info_count_count` `activity_info_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `activity_info_size_bucket` `activity_info_size_count` `activity_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `activity_payload_size_total` | counter | `namespace`, `operation`, `type` |
| `activity_schedule_to_close_latency_bucket` `activity_schedule_to_close_latency_count` `activity_schedule_to_close_latency_sum` | histogram | `activityType`, `namespace`, `operation`, `taskqueue`, `type`, `versioning_behavior`, `workflowType` |
| `activity_start_to_close_latency_bucket` `activity_start_to_close_latency_count` `activity_start_to_close_latency_sum` | histogram | `activityType`, `namespace`, `operation`, `taskqueue`, `type`, `versioning_behavior`, `workflowType` |
| `activity_success_total` | counter | `activityType`, `namespace`, `operation`, `taskqueue`, `type`, `versioning_behavior`, `workflowType` |
| `buffered_events_count_bucket` `buffered_events_count_count` `buffered_events_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `buffered_events_size_bucket` `buffered_events_size_count` `buffered_events_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `chasm_total_size_bucket` `chasm_total_size_count` `chasm_total_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `child_info_count_bucket` `child_info_count_count` `child_info_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `child_info_size_bucket` `child_info_size_count` `child_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `command_total` | counter | `commandType`, `namespace`, `operation`, `type` |
| `complete_workflow_task_sticky_enabled_count_total` | counter | `operation`, `type` |
| `event_blob_size_bucket` `event_blob_size_count` `event_blob_size_sum` | histogram | `commandType`, `namespace`, `operation`, `type` |
| `execution_info_size_bucket` `execution_info_size_count` `execution_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `execution_state_size_bucket` `execution_state_size_count` `execution_state_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `header_size_bucket` `header_size_count` `header_size_sum` | histogram | `header_callsite`, `namespace`, `operation`, `type` |
| `history_count_bucket` `history_count_count` `history_count_sum` | histogram | `namespace`, `operation`, `type` |
| `history_size_bucket` `history_size_count` `history_size_sum` | histogram | `namespace`, `operation`, `type` |
| `memo_size_bucket` `memo_size_count` `memo_size_sum` | histogram | `commandType`, `namespace`, `operation`, `type` |
| `mutable_state_size_bucket` `mutable_state_size_count` `mutable_state_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `operation_total` | counter | `namespace`, `operation`, `task_type`, `type` |
| `persisted_mutable_state_size_bucket` `persisted_mutable_state_size_count` `persisted_mutable_state_size_sum` | histogram | `archetype`, `operation`, `type` |
| `request_cancel_info_count_bucket` `request_cancel_info_count_count` `request_cancel_info_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `request_cancel_info_size_bucket` `request_cancel_info_size_count` `request_cancel_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `signal_info_count_bucket` `signal_info_count_count` `signal_info_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `signal_info_size_bucket` `signal_info_size_count` `signal_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `signal_request_id_count_bucket` `signal_request_id_count_count` `signal_request_id_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `signal_request_id_size_bucket` `signal_request_id_size_count` `signal_request_id_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `state_transition_count_bucket` `state_transition_count_count` `state_transition_count_sum` | histogram | `namespace`, `namespace_state`, `operation`, `type` |
| `timer_info_count_bucket` `timer_info_count_count` `timer_info_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `timer_info_size_bucket` `timer_info_size_count` `timer_info_size_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_activity_count_bucket` `total_activity_count_count` `total_activity_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_child_execution_count_bucket` `total_child_execution_count_count` `total_child_execution_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_namespaces` | gauge | `operation`, `type` |
| `total_request_cancel_external_count_bucket` `total_request_cancel_external_count_count` `total_request_cancel_external_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_signal_count_bucket` `total_signal_count_count` `total_signal_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_signal_external_count_bucket` `total_signal_external_count_count` `total_signal_external_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `total_user_timer_count_bucket` `total_user_timer_count_count` `total_user_timer_count_sum` | histogram | `archetype`, `namespace`, `operation`, `type` |
| `workflow_context_cleared_total` | counter | `operation`, `type` |
| `workflow_run_timeout_overrides_total` | counter | `namespace`, `operation`, `type` |
| `workflow_schedule_to_close_latency_bucket` `workflow_schedule_to_close_latency_count` `workflow_schedule_to_close_latency_sum` | histogram | `namespace`, `namespace_state`, `operation`, `taskqueue`, `type`, `workflowType` |
| `workflow_success_total` | counter | `namespace`, `namespace_state`, `operation`, `taskqueue`, `type`, `workflowType` |
| `workflow_task_attempt_bucket` `workflow_task_attempt_count` `workflow_task_attempt_sum` | histogram | `namespace`, `operation`, `type` |
| `workflow_task_timeout_overrides_total` | counter | `namespace`, `operation`, `type` |
| `workflow_tasks_completed_total` | counter | `first_attempt`, `namespace`, `operation`, `type`, `versioning_behavior` |
| `workflow_terminate_total` | counter | `namespace`, `namespace_state`, `operation`, `taskqueue`, `type`, `workflowType` |
| `workflow_timeout_total` | counter | `namespace`, `namespace_state`, `operation`, `taskqueue`, `type`, `workflowType` |

## History shards and task queues

Shard ownership, the history service's task queues and their processing.

| Metric | Type | Labels |
|--------|------|--------|
| `ack_level_update_total` | counter | `operation`, `type` |
| `acquire_shards_count_total` | counter | `operation`, `type` |
| `acquire_shards_latency_bucket` `acquire_shards_latency_count` `acquire_shards_latency_sum` | histogram | `operation`, `type` |
| `dd_cluster_metadata_callback_lock_latency_bucket` `dd_cluster_metadata_callback_lock_latency_count` `dd_cluster_metadata_callback_lock_latency_sum` | histogram | `operation`, `type` |
| `dd_cluster_metadata_lock_latency_bucket` `dd_cluster_metadata_lock_latency_count` `dd_cluster_metadata_lock_latency_sum` | histogram | `operation`, `type` |
| `dd_namespace_registry_lock_latency_bucket` `dd_namespace_registry_lock_latency_count` `dd_namespace_registry_lock_latency_sum` | histogram | `operation`, `type` |
| `dd_shard_controller_lock_latency_bucket` `dd_shard_controller_lock_latency_count` `dd_shard_controller_lock_latency_sum` | histogram | `operation`, `type` |
| `dd_shard_io_semaphore_latency_bucket` `dd_shard_io_semaphore_latency_count` `dd_shard_io_semaphore_latency_sum` | histogram | `operation`, `type` |
| `dd_shard_lock_latency_bucket` `dd_shard_lock_latency_count` `dd_shard_lock_latency_sum` | histogram | `operation`, `type` |
| `get_engine_for_shard_latency_bucket` `get_engine_for_shard_latency_count` `get_engine_for_shard_latency_sum` | histogram | `operation`, `type` |
| `history_event_notification_fanout_latency_bucket` `history_event_notification_fanout_latency_count` `history_event_notification_fanout_latency_sum` | histogram | `operation`, `type` |
| `history_event_notification_inflight_message_gauge` | gauge | `operation`, `type` |
| `history_event_notification_queueing_latency_bucket` `history_event_notification_queueing_latency_count` `history_event_notification_queueing_latency_sum` | histogram | `operation`, `type` |
| `history_workflow_execution_cache_lock_hold_duration_bucket` `history_workflow_execution_cache_lock_hold_duration_count` `history_workflow_execution_cache_lock_hold_duration_sum` | histogram | `cache_type`, `namespace_id`, `operation`, `type` |
| `new_timer_notifications_total` | counter | `operation`, `type` |
| `numshards_gauge` | gauge | `operation`, `type` |
| `queue_reader_count_bucket` `queue_reader_count_count` `queue_reader_count_sum` | histogram | `operation`, `type` |
| `queue_slice_count_bucket` `queue_slice_count_count` `queue_slice_count_sum` | histogram | `operation`, `task_category`, `type` |
| `queue_slice_count_total` | counter | `operation`, `task_category`, `type` |
| `queue_slice_pending_keys_bucket` `queue_slice_pending_keys_count` `queue_slice_pending_keys_sum` | histogram | `operation`, `type` |
| `queue_state_size_bucket` `queue_state_size_count` `queue_state_size_sum` | histogram | `task_category`, `type` |
| `queue_state_size_total` | counter | `task_category`, `type` |
| `replication_task_cleanup_count_total` | counter | `operation`, `type` |
| `replication_tasks_lag_bucket` `replication_tasks_lag_count` `replication_tasks_lag_sum` | histogram | `operation`, `target_cluster`, `type` |
| `shard_info_size_bucket` `shard_info_size_count` `shard_info_size_sum` | histogram | `type` |
| `shardinfo_immediate_queue_lag_bucket` `shardinfo_immediate_queue_lag_count` `shardinfo_immediate_queue_lag_sum` | histogram | `operation`, `task_category`, `type` |
| `shardinfo_scheduled_queue_lag_bucket` `shardinfo_scheduled_queue_lag_count` `shardinfo_scheduled_queue_lag_sum` | histogram | `operation`, `task_category`, `type` |
| `sharditem_acquisition_latency_bucket` `sharditem_acquisition_latency_count` `sharditem_acquisition_latency_sum` | histogram | `operation`, `type` |
| `sharditem_created_count_total` | counter | `operation`, `type` |
| `task_alertable_attempt_bucket` `task_alertable_attempt_count` `task_alertable_attempt_sum` | histogram | `archetype`, `attempt_stage`, `last_attempt_cause`, `namespace`, `operation`, `task_type`, `type` |
| `task_attempt_bucket` `task_attempt_count` `task_attempt_sum` | histogram | `archetype`, `namespace`, `operation`, `task_type`, `type` |
| `task_batch_complete_counter_total` | counter | `operation`, `type` |
| `task_count_bucket` `task_count_count` `task_count_sum` | histogram | `archetype`, `namespace`, `operation`, `task_category`, `type` |
| `task_latency_bucket` `task_latency_count` `task_latency_sum` | histogram | `archetype`, `namespace`, `operation`, `task_priority`, `task_type`, `type` |
| `task_latency_load_bucket` `task_latency_load_count` `task_latency_load_sum` | histogram | `archetype`, `namespace`, `operation`, `queue_reader_id`, `task_type`, `type` |
| `task_latency_processing_bucket` `task_latency_processing_count` `task_latency_processing_sum` | histogram | `archetype`, `namespace`, `operation`, `task_type`, `type` |
| `task_latency_queue_bucket` `task_latency_queue_count` `task_latency_queue_sum` | histogram | `archetype`, `namespace`, `operation`, `queue_reader_id`, `task_priority`, `task_type`, `type` |
| `task_latency_schedule_bucket` `task_latency_schedule_count` `task_latency_schedule_sum` | histogram | `archetype`, `namespace`, `operation`, `task_priority`, `task_type`, `type` |
| `task_processing_no_persistence_latency_bucket` `task_processing_no_persistence_latency_count` `task_processing_no_persistence_latency_sum` | histogram | `archetype`, `namespace`, `operation`, `task_type`, `type` |
| `task_requests_total` | counter | `archetype`, `namespace`, `operation`, `task_priority`, `task_type`, `type` |
| `task_rescheduler_pending_tasks_bucket` `task_rescheduler_pending_tasks_count` `task_rescheduler_pending_tasks_sum` | histogram | `operation`, `type` |
| `task_schedule_to_start_latency_bucket` `task_schedule_to_start_latency_count` `task_schedule_to_start_latency_sum` | histogram | `namespace`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `tasks_per_shardinfo_update_bucket` `tasks_per_shardinfo_update_count` `tasks_per_shardinfo_update_sum` | histogram | `type` |
| `time_between_shardinfo_update_bucket` `time_between_shardinfo_update_count` `time_between_shardinfo_update_sum` | histogram | `type` |

## Matching

Task queue polls, backlogs, partitions and task dispatch on the matching service.

| Metric | Type | Labels |
|--------|------|--------|
| `approximate_backlog_count` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_priority`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `approximate_backlog_age_seconds` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_priority`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `force_loaded_task_queue_partition_unnecessarily_count_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `force_loaded_task_queue_partitions_count_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `forwarded_per_tl_total` | counter | `namespace`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `forwarded_total` | counter | `namespace`, `operation`, `service_role`, `type` |
| `loaded_physical_task_queue_count` | gauge | `namespace`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `versioned` |
| `loaded_task_queue_count` | gauge | `namespace`, `operation`, `task_type`, `type` |
| `loaded_task_queue_family_count` | gauge | `namespace`, `operation`, `type` |
| `loaded_task_queue_partition_count` | gauge | `namespace`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `local_to_local_matches_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `no_poller_tasks_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `partition_cache_size` | gauge | `type` |
| `partition_scale_read` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `partition_scale_target` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `partition_scale_write` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `pending_polls` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `pending_tasks_bucket` `pending_tasks_count` `pending_tasks_sum` | histogram | `operation`, `type` |
| `physical_approximate_backlog_count` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_priority`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `physical_approximate_backlog_age_seconds` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_priority`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `poll_latency_bucket` `poll_latency_count` `poll_latency_sum` | histogram | `forwarded`, `namespace`, `namespace_state`, `operation`, `partition`, `poll_result`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `poll_success_sync_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `poll_success_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `poll_timeouts_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `poller_scale_decision_total` | counter | `decision`, `namespace`, `namespace_state`, `operation`, `partition`, `reason`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `syncmatch_latency_bucket` `syncmatch_latency_count` `syncmatch_latency_sum` | histogram | `namespace`, `operation`, `partition`, `task_type`, `taskqueue`, `type` |
| `task_dispatch_latency_bucket` `task_dispatch_latency_count` `task_dispatch_latency_sum` | histogram | `forwarded`, `namespace`, `operation`, `partition`, `source`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `task_lag_per_tl` | gauge | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `task_queue_started_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `task_queue_stopped_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `task_write_latency_bucket` `task_write_latency_count` `task_write_latency_sum` | histogram | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `tasks_added_total` | counter | `forwarded`, `namespace`, `namespace_state`, `operation`, `partition`, `task_add_result`, `task_type`, `taskqueue`, `type`, `versioning_behavior`, `worker_version` |
| `tasks_dropped_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `reason`, `task_type`, `taskqueue`, `type`, `worker_version` |

## System worker SDK

The Temporal Go SDK inside the worker service (system workflows such as the scavengers), and the worker registry.

| Metric | Type | Labels |
|--------|------|--------|
| `temporal_activity_execution_latency_bucket` `temporal_activity_execution_latency_count` `temporal_activity_execution_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_activity_poll_no_task_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_activity_succeed_endtoend_latency_bucket` `temporal_activity_succeed_endtoend_latency_count` `temporal_activity_succeed_endtoend_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_long_request_attempt_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_long_request_latency_bucket` `temporal_long_request_latency_count` `temporal_long_request_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_long_request_latency_attempt_bucket` `temporal_long_request_latency_attempt_count` `temporal_long_request_latency_attempt_sum` | histogram | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_long_request_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_num_pollers` | gauge | `activity_type`, `client_name`, `namespace`, `poller_type`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_poller_start_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_attempt_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_failure_attempt_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `status_code`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_failure_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `status_code`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_latency_bucket` `temporal_request_latency_count` `temporal_request_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_latency_attempt_bucket` `temporal_request_latency_attempt_count` `temporal_request_latency_attempt_sum` | histogram | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_request_total` | counter | `activity_type`, `client_name`, `namespace`, `operation`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_sticky_cache_forced_eviction_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_sticky_cache_hit_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_sticky_cache_size` | gauge | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_worker_start_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_worker_task_slots_available` | gauge | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_worker_task_slots_used` | gauge | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_completed_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_endtoend_latency_bucket` `temporal_workflow_endtoend_latency_count` `temporal_workflow_endtoend_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_task_execution_latency_bucket` `temporal_workflow_task_execution_latency_count` `temporal_workflow_task_execution_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_task_queue_poll_empty_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_task_queue_poll_succeed_total` | counter | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_task_replay_latency_bucket` `temporal_workflow_task_replay_latency_count` `temporal_workflow_task_replay_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `temporal_workflow_task_schedule_to_start_latency_bucket` `temporal_workflow_task_schedule_to_start_latency_count` `temporal_workflow_task_schedule_to_start_latency_sum` | histogram | `activity_type`, `client_name`, `namespace`, `task_queue`, `type`, `worker_type`, `workflow_type` |
| `worker_heartbeat_count_total` | counter | `namespace`, `task_type`, `taskqueue`, `type` |
| `worker_registry_activity_slots_used_bucket` `worker_registry_activity_slots_used_count` `worker_registry_activity_slots_used_sum` | histogram | `type` |
| `worker_registry_capacity_utilization` | gauge | `type` |
| `worker_registry_eviction_blocked_by_age` | gauge | `type` |
| `worker_registry_worker_count` | gauge | `namespace`, `type` |
| `worker_registry_workers_added_total` | counter | `type` |
| `worker_registry_workers_per_process_bucket` `worker_registry_workers_per_process_count` `worker_registry_workers_per_process_sum` | histogram | `type` |

## Clients, caches and locks

Inter-service clients, caches, locks and semaphores, namespace registry and membership.

| Metric | Type | Labels |
|--------|------|--------|
| `batcher_processor_requests_total` | counter | `namespace_id`, `operation`, `type` |
| `build_age` | gauge | `build_date`, `build_platform`, `build_version`, `git_revision`, `go_version`, `type` |
| `build_information` | gauge | `build_date`, `build_platform`, `build_version`, `git_revision`, `go_version`, `type` |
| `cache_entry_age_on_get_bucket` `cache_entry_age_on_get_count` `cache_entry_age_on_get_sum` | histogram | `cache_type`, `type` |
| `cache_latency_bucket` `cache_latency_count` `cache_latency_sum` | histogram | `cache_type`, `namespace_id`, `operation`, `type` |
| `cache_miss_total` | counter | `cache_type`, `namespace_id`, `operation`, `type` |
| `cache_pinned_usage` | gauge | `cache_type`, `type` |
| `cache_requests_total` | counter | `cache_type`, `namespace_id`, `operation`, `type` |
| `cache_size` | gauge | `cache_type`, `type` |
| `cache_ttl_bucket` `cache_ttl_count` `cache_ttl_sum` | histogram | `cache_type`, `type` |
| `cache_usage` | gauge | `cache_type`, `type` |
| `client_errors_total` | counter | `error_type`, `namespace`, `operation`, `service_role`, `type` |
| `client_latency_bucket` `client_latency_count` `client_latency_sum` | histogram | `namespace`, `operation`, `service_role`, `type` |
| `client_requests_total` | counter | `namespace`, `operation`, `service_role`, `type` |
| `dynamic_config_update_failure` | gauge | `type` |
| `host_rps_limit` | gauge | `type` |
| `lease_requests_total` | counter | `namespace`, `namespace_state`, `operation`, `partition`, `task_type`, `taskqueue`, `type`, `worker_version` |
| `lock_latency_bucket` `lock_latency_count` `lock_latency_sum` | histogram | `operation`, `type` |
| `lock_requests_total` | counter | `operation`, `type` |
| `membership_changed_count_total` | counter | `operation`, `type` |
| `namespace_registry_refresh_latency_bucket` `namespace_registry_refresh_latency_count` `namespace_registry_refresh_latency_sum` | histogram | `operation`, `type` |
| `restarts_total` | counter | `type` |
| `semaphore_latency_bucket` `semaphore_latency_count` `semaphore_latency_sum` | histogram | `operation`, `priority`, `type` |
| `semaphore_requests_total` | counter | `operation`, `priority`, `type` |
| `version_check_latency_bucket` `version_check_latency_count` `version_check_latency_sum` | histogram | `operation`, `type` |

## Go runtime

Go runtime memory, garbage collection and goroutines, and the metrics library's own counts.

| Metric | Type | Labels |
|--------|------|--------|
| `gomaxprocs` | gauge | `type` |
| `memory_allocated` | gauge | `type` |
| `memory_frees` | gauge | `type` |
| `memory_gc_pause_ms_bucket` `memory_gc_pause_ms_count` `memory_gc_pause_ms_sum` | histogram | `type` |
| `memory_heap` | gauge | `type` |
| `memory_heap_objects` | gauge | `type` |
| `memory_heapidle` | gauge | `type` |
| `memory_heapinuse` | gauge | `type` |
| `memory_heapreleased` | gauge | `type` |
| `memory_mallocs` | gauge | `type` |
| `memory_num_gc_bucket` `memory_num_gc_count` `memory_num_gc_sum` | histogram | `type` |
| `memory_num_gc_last` | gauge | `type` |
| `memory_pause_total_ns_last` | gauge | `type` |
| `memory_stack` | gauge | `type` |
| `num_goroutines` | gauge | `type` |
| `prometheus_metric_definition_conflicts_total` | counter | `type` |
| `tally_internal_counter_cardinality` | gauge | `exported_instance`, `host`, `version` |
| `tally_internal_gauge_cardinality` | gauge | `exported_instance`, `host`, `version` |
| `tally_internal_histogram_cardinality` | gauge | `exported_instance`, `host`, `version` |
| `tally_internal_num_active_scopes` | gauge | `exported_instance`, `host`, `version` |

## Scrape

Series the collector adds for each scrape target.

| Metric | Type | Labels |
|--------|------|--------|
| `scrape_duration_seconds` | gauge |  |
| `scrape_samples_post_metric_relabeling` | gauge |  |
| `scrape_samples_scraped` | gauge |  |
| `scrape_series_added` | gauge |  |
| `target_info` | gauge |  |
| `up` | gauge |  |

