package com.rustyrazorblade.easydblab.common

/**
 * The AWS adapter's constants: the AWS account and IAM names, S3, EMR, OpenSearch, SSM Session
 * Manager and the Packer image build.
 *
 * They were nested objects of [Constants] until the AWS adapter became its own module; they live
 * in the shared AWS library (`:aws-common`). The neutral `Constants` lives in `:target-api`,
 * which names no provider, so these moved here and kept their object names: `Constants.AWS.Roles`
 * is now `AwsConstants.AWS.Roles`. The few that the neutral cluster model reads stayed in `Constants`
 * (`Constants.ObjectStorage`, `Constants.Spark`, `Constants.ImageBuild`).
 */
object AwsConstants {
    // AWS configuration
    object AWS {
        const val DEFAULT_CREDENTIALS_NAME = "awscredentials"

        // What the shown IAM policies read where the account goes when no account is known: setup
        // paths with no working credentials pass it to AWSPolicy.UserIAM.loadAll in place of the
        // real account, which fills the templates' `__ACCOUNT_ID__` placeholder with it.
        const val ACCOUNT_ID_PLACEHOLDER = "ACCOUNT_ID"

        // The shared-credentials file the tool writes holds one profile under this name; the AWS CLI
        // (Packer, SSM sessions) is pointed at the file with SHARED_CREDENTIALS_FILE_ENV.
        const val CREDENTIALS_FILE_PROFILE = "default"
        const val SHARED_CREDENTIALS_FILE_ENV = "AWS_SHARED_CREDENTIALS_FILE"

        // Where the AWS CLI reads its config file. Static-key SSM sessions point it at
        // NO_CONFIG_FILE, which the CLI reads as no file at all, so ~/.aws/config cannot apply.
        const val CONFIG_FILE_ENV = "AWS_CONFIG_FILE"
        const val NO_CONFIG_FILE = "/dev/null"
        const val SSH_KEY_ENV = "EASY_DB_LAB_SSH_KEY"

        // AMI configuration
        const val AMI_PATTERN_TEMPLATE = "rustyrazorblade/images/easy-db-lab-cassandra-%s-*"

        // EC2 error code for instance ids it does not know yet; right after RunInstances this is
        // eventual consistency, not a missing instance.
        const val EC2_INSTANCE_NOT_FOUND = "InvalidInstanceID.NotFound"

        // EC2 error code for a key pair name it does not know in the region.
        const val EC2_KEY_PAIR_NOT_FOUND = "InvalidKeyPair.NotFound"

        // EC2 error code for a key pair name already taken in the region.
        const val EC2_KEY_PAIR_DUPLICATE = "InvalidKeyPair.Duplicate"

        // EC2 error code for a launch AWS has no capacity for. AWS answers it with HTTP 500, so
        // the retry policy must name it: it is a shortage, not a transient server error.
        const val EC2_INSUFFICIENT_CAPACITY = "InsufficientInstanceCapacity"

        /**
         * AWS error codes, grouped by what the user must do. `AwsErrorHandler` checks the code
         * before the HTTP status, because STS, IAM and S3 answer 403 for bad credentials.
         */
        object ErrorCodes {
            val CREDENTIALS =
                setOf(
                    "ExpiredToken",
                    "ExpiredTokenException",
                    "RequestExpired",
                    "AuthFailure",
                    "InvalidClientTokenId",
                    "UnrecognizedClientException",
                    "InvalidAccessKeyId",
                    "SignatureDoesNotMatch",
                    "InvalidSignatureException",
                    "InvalidToken",
                    "TokenRefreshRequired",
                    "MissingAuthenticationToken",
                    "IncompleteSignature",
                )

            val PERMISSION_DENIED =
                setOf(
                    "AccessDenied",
                    "AccessDeniedException",
                    "UnauthorizedOperation",
                )

            /** A 403 from clock skew is neither a credentials nor a permission problem. */
            const val CLOCK_SKEW = "RequestTimeTooSkewed"

            /**
             * Prefixes of the `SdkClientException` messages a credentials or SSO token provider raises when it finds
             * no usable credentials. They count only together with [CREDENTIALS_PROVIDER_PACKAGES]. The legacy SSO
             * profile's expired session has its own type, `ExpiredTokenException`, so it needs no message here; an
             * `sso_session` profile's `SsoOidcTokenProvider` raises the last two.
             */
            val CREDENTIALS_MESSAGES =
                listOf(
                    "Unable to load credentials",
                    "Profile file contained no credentials for profile",
                    "Token is expired",
                    "Unable to load SSO token",
                )

            /**
             * The SDK packages whose providers raise a missing-credentials `SdkClientException`: the credentials
             * providers, the SSO OIDC token provider and the SSO credentials provider.
             */
            val CREDENTIALS_PROVIDER_PACKAGES =
                listOf(
                    "software.amazon.awssdk.auth.credentials.",
                    "software.amazon.awssdk.services.ssooidc.",
                    "software.amazon.awssdk.services.sso.",
                )

            /** The SDK package of the exception builders, skipped to find the code that raised an exception. */
            const val SDK_EXCEPTION_PACKAGE = "software.amazon.awssdk.core.exception."
        }

        // IAM Role Names
        object Roles {
            const val EC2_INSTANCE_ROLE = "EasyDBLabEC2Role"
            const val EMR_SERVICE_ROLE = "EasyDBLabEMRServiceRole"
            const val EMR_EC2_ROLE = "EasyDBLabEMREC2Role"
        }

        // Inline policy names on the EC2 instance role
        object InlinePolicies {
            const val S3_ACCESS = "S3Access"
            const val SESSION_MANAGER = "SessionManagerInstance"
        }
    }

    // S3 configuration
    object S3 {
        /** Prefix for all easy-db-lab S3 buckets */
        const val BUCKET_PREFIX = "easy-db-lab-"

        /** ID for the S3 bucket metrics configuration used for CloudWatch request metrics */
        const val METRICS_CONFIGURATION_ID = "easy-db-lab-request-metrics"

        /** Account bucket tag key: the easy-db-lab profile that created the bucket */
        const val PROFILE_TAG_KEY = "Profile"

        /** Account bucket tag key: the email of the profile that created the bucket */
        const val OWNER_TAG_KEY = "Owner"

        /** Data bucket tag key: the id of the cluster the bucket belongs to */
        const val CLUSTER_ID_TAG_KEY = "cluster_id"

        /** Data bucket tag key: the name of the cluster the bucket belongs to */
        const val CLUSTER_NAME_TAG_KEY = "cluster_name"
    }

    // EMR configuration
    object EMR {
        const val POLL_INTERVAL_MS = 5000L
        const val MAX_POLL_TIMEOUT_MS = 4 * 60 * 60 * 1000L // 4 hours
        const val LOG_INTERVAL_POLLS = 12 // Log every 12 polls (60 seconds at 5s interval)
        const val COMMAND_RUNNER_JAR = "command-runner.jar"

        /** Directory, relative to the working directory, that downloaded EMR logs are saved under. */
        const val LOCAL_LOGS_DIR = "logs"
        const val SPARK_SUBMIT_COMMAND = "spark-submit"

        // Display formatting for spark jobs table
        const val JOB_NAME_MAX_LENGTH = 30
        const val TRUNCATION_SUFFIX_LENGTH = 3 // Length of "..."

        // Log display settings
        const val STDERR_TAIL_LINES = 100

        const val DEFAULT_RELEASE_LABEL = "emr-spark-8.0.0"

        // S3 prefix for EMR logs
        const val S3_LOG_PREFIX = "spark/emr-logs/"

        // Log ingestion wait time (ms) - time to wait for logs to be ingested into Loki
        const val LOG_INGESTION_WAIT_MS = 5000L

        // Maximum log lines to display on job failure
        const val MAX_LOG_LINES = 100

        // After a step fails, how often to check for the stderr EMR uploads once the step has ended,
        // and how many checks to make. EMR uploads a step's logs every five minutes while it runs
        // and once more after it ends; the final copy has been seen five minutes after the failure.
        const val FINAL_STDERR_POLL_INTERVAL_MS = 15_000L
        const val FINAL_STDERR_MAX_ATTEMPTS = 28
    }

    // OpenSearch configuration
    object OpenSearch {
        const val DEFAULT_VERSION = "2.11"
        const val DEFAULT_INSTANCE_TYPE = "r8g.xlarge.search"
        const val DEFAULT_INSTANCE_COUNT = 1
        const val DEFAULT_EBS_SIZE_GB = 100
        const val POLL_INTERVAL_MS = 30_000L // 30 seconds - domains take 10-30 min to create
        const val MAX_POLL_TIMEOUT_MS = 45 * 60 * 1000L // 45 minutes max wait
        const val LOG_INTERVAL_POLLS = 2 // Log every 2 polls (60 seconds at 30s interval)
        const val DOMAIN_NAME_MAX_LENGTH = 28 // AWS OpenSearch domain names must be 3-28 lowercase chars

        /** The port of a domain's enforced-HTTPS endpoint. */
        const val HTTPS_PORT = 443

        /** The signing token a reserved `opensearch` kit-ref target passes: sign requests with SigV4. */
        const val SIGNING = "aws-sigv4"
    }

    // AWS Systems Manager Session Manager, used as the SSH transport when a profile selects `ssm`
    object Ssm {
        /** The AWS CLI executable. Session Manager sessions are started through it. */
        const val AWS_CLI = "aws"

        /** The Session Manager plugin the AWS CLI hands each session to. */
        const val SESSION_MANAGER_PLUGIN = "session-manager-plugin"

        /** AWS-owned document that bridges a session's stdin/stdout to a port on the instance. */
        const val SSH_SESSION_DOCUMENT = "AWS-StartSSHSession"

        /** AWS-owned document that forwards a local port to a port on the instance. */
        const val PORT_FORWARD_DOCUMENT = "AWS-StartPortForwardingSession"

        /**
         * How long SSH key exchange and authentication may take through an SSM port forward. A
         * healthy one takes about 1-1.5s over the loopback forward; a forward that accepts TCP and
         * then carries nothing would otherwise hold each attempt for MINA's 120s default.
         */
        const val SSH_AUTH_TIMEOUT_SECONDS = 30L

        /** Prefix of the line the AWS CLI prints with a new session's ID, which TerminateSession needs. */
        const val SESSION_ID_MARKER = "Starting session with SessionId: "

        /**
         * How long stopping forwards waits, in total, for their TerminateSession calls (they run in
         * parallel), and the SSM client's overall API call timeout. 20s because HTTPS to SSO and
         * SSM can take 5-8s on a slow network, and an unended session stays open for Session
         * Manager's 20-minute idle timeout. Still bounded, so a call that never answers cannot hold
         * up the JVM shutdown hook for longer than this.
         */
        const val TERMINATE_SESSION_TIMEOUT_SECONDS = 20L

        /**
         * The SSM client's timeout for one TerminateSession attempt. Below the 20s total so the
         * SDK's retries (three attempts in its standard mode) fit inside it, instead of one slow
         * attempt using the whole budget.
         */
        const val TERMINATE_SESSION_ATTEMPT_TIMEOUT_SECONDS = 6L

        /** Line the Session Manager plugin prints once a port-forward listener is accepting connections. */
        const val PORT_FORWARD_READY_MARKER = "Waiting for connections"

        /** Address a port-forwarding session listens on. */
        const val LOCAL_FORWARD_ADDRESS = "127.0.0.1"

        /** How long a port-forwarding session gets to report ready before it is killed. */
        const val PORT_FORWARD_READY_TIMEOUT_SECONDS = 60L

        /** How long a forwarding process gets to exit after SIGTERM before it is killed outright. */
        const val PROCESS_STOP_GRACE_SECONDS = 5L

        /** How long a local `--version` check of the AWS CLI or the plugin may run. */
        const val TOOL_CHECK_TIMEOUT_SECONDS = 10L

        /** Most recent plugin output lines kept for error messages. */
        const val TRANSCRIPT_MAX_LINES = 50
        const val AWS_CLI_INSTALL_HINT =
            "brew install awscli (or https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html)"

        const val PLUGIN_INSTALL_HINT =
            "brew install --cask session-manager-plugin " +
                "(or https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html)"
    }

    // Packer configuration
    object Packer {
        // Packer's communicator interface for reaching the builder over SSM Session Manager
        const val SESSION_MANAGER_INTERFACE = "session_manager"

        // The Packer image used under the `ssm` SSH transport: built locally from SSM_DOCKERFILE_RESOURCE.
        // "localhost/" keeps the name identical under Docker and Podman, which prefixes local builds with it.
        const val SSM_IMAGE_NAME = "localhost/easy-db-lab/packer-ssm"
        const val SSM_DOCKERFILE_RESOURCE = "/com/rustyrazorblade/easydblab/containers/packer-ssm.Dockerfile"

        // Hex characters of the Dockerfile's SHA-256 used as the SSM image tag
        const val SSM_IMAGE_TAG_LENGTH = 12

        // How often Packer sends an SSH keepalive request to the builder (`ssh_keep_alive_interval`).
        const val SSH_KEEP_ALIVE_INTERVAL = "10s"

        // How long one SSH read or write may wait before Packer drops the connection
        // (`ssh_read_write_timeout`). Keepalive replies arrive every SSH_KEEP_ALIVE_INTERVAL on a live
        // stream, so a quiet script never reaches it; a dead stream (an SSM session that still shows
        // Connected but carries no data) fails within this bound instead of hanging the build.
        const val SSH_READ_WRITE_TIMEOUT = "2m"

        // Packer runs with its debug log written here inside the container, so a failed build can be
        // classified from the log (the session-drop check reads it), and the log is kept on the host.
        // On the host, each attempt's log lives under <profile>/packer-logs/<attempt dir>, readable by
        // the owner only: it holds the Session Manager session token of an `ssm` build.
        const val CONTAINER_LOG_DIR = "/packer-log"
        const val LOG_PATH_ENV = "PACKER_LOG_PATH"
        const val HOST_LOGS_DIR = "packer-logs"
        const val HOST_LOG_DIR_PERMISSIONS = "rwx------"
        const val HOST_LOG_FILE_PERMISSIONS = "rw-------"
        const val LOG_FILE_NAME = "packer.log"
        const val LOG_DIR_TIMESTAMP_PATTERN = "yyyyMMdd-HHmmss"

        // Hex characters of a random UUID used as a build id: unique enough across concurrent builds.
        const val BUILD_ID_LENGTH = 12

        // Prefix of the key pair a build in a region other than the profile's imports the profile's
        // public key under, for that build only; the build id completes the name.
        const val BUILD_KEY_PAIR_PREFIX = "easy-db-lab-build-"

        // Attempts per AMI build: a build whose SSH session to the builder dropped runs again, from a
        // new builder instance, up to this many times in total. Any other failure is not retried.
        const val MAX_BUILD_ATTEMPTS = 3

        // Pause between a dropped attempt's builder being torn down and the next attempt.
        const val BUILD_RETRY_DELAY_SECONDS = 15L

        // The bound on one `packer build`: a container still running after this is stopped and the
        // build fails. Builds take 10-30 minutes; the read/write timeout ends a dead stream long before.
        const val BUILD_TIMEOUT_MINUTES = 60L
    }
}
