# Setup

## Purpose

Manages user profile creation, AWS credential configuration, and IAM resource initialization required before cluster provisioning.
## Requirements
### Requirement: Profile Setup

The system MUST provide an interactive workflow to create a user profile for one destination.  For
the AWS destination it collects AWS credentials, region, and key pair configuration.

The workflow SHALL be reached as `easy-db-lab profile setup`. The former top-level names
`setup-profile` and `setup` SHALL NOT resolve.

`profile setup --name <name>` SHALL set up the profile `<name>`: the name is read from the parsed
command, never from the arguments before the parse, and outside the REPL the CLI SHALL run once
more with `<name>` as the active profile, whatever the other sources name. A `--name` that breaks
the profile name rule SHALL be refused in one line naming the option, the value and the rule. The
start is resolved before the parse, so an `EASY_DB_LAB_PROFILE` value that breaks the rule SHALL
refuse `profile setup --name <name>` too, with the variable's own one-line remedy. Setup SHALL NOT
bind a directory. Without `--name`, setup sets up the active
profile. Setup SHALL NOT change the account default (`default-profile`); when the profile it set up
is not the account default, it SHALL print `Run 'easy-db-lab profile use --global <name>' to make it the
default.` Setup SHALL refuse to run, naming the file and its remedy, when a profile file the active
profile's resolution depends on cannot be read. In the REPL, whose profile is fixed when it starts,
a `--name` that is not the REPL's profile SHALL be refused, telling the user to restart the REPL.

Setup SHALL run in two parts. The shared part asks the owner's email before the destination part
runs, and, only when the destination's target is a VM (`TargetPlugin.isVm`), the AxonOps and
Tailscale settings after it. The destination part is the destination's own questions, checks and
resources, and it SHALL NOT ask the email, AxonOps or Tailscale. The order is: for a new profile the
destination picker and the destination's welcome text, then the email, then the destination part,
then the AxonOps and Tailscale settings. A saved profile keeps its email unless it has none; an email
asked for a saved profile SHALL be saved before the destination part runs, and for a new profile
(which has no `profile.yaml` until the destination part saves one) the destination part's first save
SHALL write the email it was given; a setup that stops before that save asks for the email again on the next run. A new profile holds no AxonOps or Tailscale value, so it asks
none and prints the Tailscale instructions; a saved profile reviews each of them with its saved value
as the default.

`profile setup --overwrite` SHALL, for a saved profile, state that changing the destination or the
region of the profile makes every command, `down` included, refuse to run in a workspace bound to it,
then ask `Start profile <name> (<destination>) again? (yes/no)` with `no` as the default. `no` SHALL
change nothing. `yes` SHALL run the destination picker and the full setup with no saved value as a
default, the AxonOps and Tailscale settings of a VM target included (asked with blank defaults, so
the replaced file's values are not dropped without a question); the first save replaces `profile.yaml`
only, and the other files in the profile directory stay. The destination part SHALL receive the
replaced profile's values apart from the saved ones (never as defaults). The AWS destination SHALL
keep the replaced profile's account bucket when the region is unchanged and the account of the
validated credentials owns the bucket (a HeadBucket naming that account as the expected owner
succeeds), and print that it keeps it; it SHALL decide before it saves the new profile, with a client
built from the validated credentials, and save the kept bucket in that first save; when the region
or the account changes it SHALL create a new bucket. It SHALL always create a new key pair. `no` SHALL print `Profile <name> not changed.`. With no saved profile it is a plain setup. With `--name`, the restarted run applies it.

#### Scenario: Setup asks the email before the destination and the VM settings after

- **GIVEN** a new profile on a destination whose target is a VM
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** the email question comes first, then the destination's questions, then the AxonOps and Tailscale step.
- **AND** a destination whose target is not a VM asks neither AxonOps nor Tailscale.

#### Scenario: A saved profile with no email is asked for it first

- **GIVEN** a saved profile whose email is blank
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** the email is asked and saved before the destination part starts.

#### Scenario: --overwrite answered no changes nothing

- **GIVEN** a saved profile
- **WHEN** the user runs `easy-db-lab profile setup --overwrite` and answers `no`
- **THEN** `profile.yaml` is unchanged and the destination part does not run.

#### Scenario: --overwrite answered yes starts again

- **GIVEN** a saved profile and a file `cassandra_versions/x` in its directory
- **WHEN** the user runs `easy-db-lab profile setup --overwrite` and answers `yes`
- **THEN** no question shows a saved value as its default, and `profile.yaml` is replaced.
- **AND** `cassandra_versions/x` stays.

#### Scenario: --overwrite keeps the account bucket for the same account and region

- **GIVEN** a saved AWS profile with an account bucket
- **WHEN** the user runs `easy-db-lab profile setup --overwrite`, answers `yes`, and gives the same region and credentials of the same account
- **THEN** the profile names the same account bucket, no bucket is created, and the key pair is a new one.

#### Scenario: --overwrite creates a new bucket when the region or the account changes

- **GIVEN** a saved AWS profile with an account bucket
- **WHEN** the user runs `easy-db-lab profile setup --overwrite`, answers `yes`, and gives another region, or credentials of another account
- **THEN** a new account bucket is created and saved, and the old bucket stays in its account.

#### Scenario: First-time user runs setup

- **GIVEN** a first-time user
- **WHEN** they run `easy-db-lab profile setup`
- **THEN** setup states the destination, then prompts for the AWS profile or credentials, region, and key pair selection.

#### Scenario: A profile that does not exist yet is created

- **GIVEN** a profile name `lab` with no profile directory
- **WHEN** the user runs `easy-db-lab profile setup --name lab`
- **THEN** it prompts and completes, without a "User configuration file not found" error.
- **AND** `default-profile` is unchanged, and setup prints `Run 'easy-db-lab profile use --global lab' to make it the default.`

#### Scenario: --name wins over the environment and binds nothing

- **GIVEN** `EASY_DB_LAB_PROFILE=ops` and a directory with no `state.local.json`
- **WHEN** the user runs `easy-db-lab profile setup --name lab`
- **THEN** it sets up `lab`, under `profiles/lab`, and the bucket it creates is tagged with `lab`.
- **AND** no `state.local.json` is written, and `default-profile` is unchanged.

#### Scenario: An invalid --name is refused

- **WHEN** the user runs `easy-db-lab profile setup --name 'a b'`
- **THEN** it prints one line, `--name 'a b' is not a valid profile name`, with the profile name rule, and exits non-zero.
- **AND** nothing is set up.

#### Scenario: An invalid EASY_DB_LAB_PROFILE refuses setup --name

- **GIVEN** `EASY_DB_LAB_PROFILE='a b'`
- **WHEN** the user runs `easy-db-lab profile setup --name lab`
- **THEN** it prints one line naming the variable and saying to unset it, and exits non-zero.
- **AND** `profiles/lab` is not created.

#### Scenario: Setting up the account default prints no hint

- **GIVEN** no `default-profile`, so the account default is the built-in `default`
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** it sets up `default` and prints no `profile use` hint.

#### Scenario: Existing profile reviewed on re-run

- **GIVEN** a completed profile: it can authenticate and holds a key pair and an S3 bucket
- **WHEN** the user runs `easy-db-lab profile setup` again
- **THEN** existing settings are available for review and modification.
- **AND** the profile's S3 bucket and key pair gain any marker tag (`easy_db_lab`, `easy_cass_lab`) they lack, keeping their other tags; a key pair without the legacy marker is left alone. This runs before the review prompts and needs working credentials; a failure, or a key pair the profile names that no longer exists, stops setup before any setting changes.

#### Scenario: Incomplete profile finishes setup

- **GIVEN** a profile that can authenticate but has a blank key pair or a blank S3 bucket
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** the full setup runs: it keeps the values the profile holds, asks only for what is missing (an AWS profile name the profile already holds is not asked again), and creates the missing key pair, IAM roles, bucket and Packer VPC, then reviews the AxonOps and Tailscale settings with their saved values as defaults
- **AND** the saved profile holds the new key pair name and account bucket.

#### Scenario: Former top-level names no longer resolve

- **WHEN** the user runs `easy-db-lab setup-profile` or `easy-db-lab setup`
- **THEN** the CLI does not resolve either as a top-level command.

#### Scenario: A hidden prompt with no terminal refuses setup

- **GIVEN** a process whose input is not an interactive terminal (a pipe, a file or a closed input)
- **WHEN** profile setup asks for a hidden answer, such as a secret key
- **THEN** setup stops at that prompt and saves no answer to it or to a later prompt, names the profile and the prompt, says that setup needs an interactive terminal and to run `easy-db-lab profile setup --name <name>` in one, and exits non-zero
- **AND** it never ends in a raw console error.

#### Scenario: Guidance names the current command

- **GIVEN** any CLI message that directs the user to configure their profile
- **WHEN** that message is shown
- **THEN** it names `easy-db-lab profile setup`.

### Requirement: AWS Resource Initialization

The system MUST initialize required AWS resources (IAM roles, S3 bucket, VPC) as part of setup.

#### Scenario: Resources created on setup completion

- **GIVEN** valid AWS credentials
- **WHEN** the user completes setup
- **THEN** IAM roles, an S3 bucket, and networking resources are created or verified.

#### Scenario: Missing resources created and existing ones reused

- **GIVEN** partially configured AWS resources
- **WHEN** setup runs
- **THEN** missing resources are created and existing ones are reused.

### Requirement: IAM Policy Visibility

The system MUST allow users to view the IAM policies required for operation. The displayed
policies MUST include the permissions needed to open SSM Session Manager sessions to cluster
instances.

#### Scenario: User views required IAM policies

- **GIVEN** a user troubleshooting permissions
- **WHEN** they request IAM policy display
- **THEN** the required policies are shown with account-specific values substituted.

#### Scenario: Displayed policies cover SSM sessions

- **GIVEN** a user requesting IAM policies from an administrator
- **WHEN** they display the required policies
- **THEN** the policies grant starting SSM sessions, using the SSH and port-forwarding session documents, only to the account's instances tagged `easy_cass_lab=1`
- **AND** they grant terminating and resuming only the user's own sessions

### Requirement: AWS Reconfiguration

The system MUST allow reconfiguring AWS resources without full profile re-setup.

#### Scenario: Reconfigure without changing credentials

- **GIVEN** an existing profile
- **WHEN** the user reconfigures AWS resources
- **THEN** IAM roles and infrastructure are updated without modifying credential settings.

### Requirement: AWS SSO credential resolution

When a user profile is configured with the name of an AWS profile backed by an SSO session (IAM Identity Center), the system MUST resolve AWS credentials through that profile. The system MUST NOT require static access keys when a valid SSO-backed profile is configured and an active SSO login exists.

#### Scenario: SSO-backed profile resolves credentials
- **WHEN** a user configures their profile with the name of an AWS profile backed by an SSO session and has an active SSO login
- **THEN** AWS operations authenticate using the SSO-derived credentials without requiring static access keys

#### Scenario: SSO session not logged in
- **WHEN** a user configures an SSO-backed profile but has no active SSO login (no cached token)
- **THEN** the tool surfaces the AWS SDK authentication error directing the user to log in (e.g. `aws sso login --profile <name>`)

### Requirement: AMI building uses resolved credentials

AMI building (which runs Packer in a container with its own credential resolution) MUST authenticate using credentials resolved through the same AWS credential provider as the rest of the tool, not static access keys read directly from saved configuration. When the resolved credentials are temporary (carry a session token), the credentials supplied to the Packer container MUST include that session token.

#### Scenario: Build under SSO supplies session token
- **WHEN** AMI building runs while the active profile resolves to temporary SSO credentials
- **THEN** the credentials file provided to Packer contains the access key, secret, and session token, allowing the build to authenticate

#### Scenario: Build under static keys omits session token
- **WHEN** AMI building runs while the active profile resolves to long-lived static credentials
- **THEN** the credentials file provided to Packer contains the access key and secret with no session token line

### Requirement: Setup tolerates IAM propagation delay

Applying the S3 bucket policy (whose principals are the just-created IAM roles) MUST be resilient to IAM eventual consistency. When S3 rejects the policy because a role is not yet visible ("Invalid principal in policy"), the operation MUST retry with backoff rather than failing immediately. Permission errors (403) MUST NOT be retried. If the operation ultimately fails for the propagation reason, the surfaced error MUST explain the cause and direct the user to re-run setup, not expose a raw SDK exception.

#### Scenario: Transient invalid-principal error is retried
- **WHEN** the S3 bucket policy is applied while the referenced IAM role has not yet propagated
- **THEN** the application retries with backoff and succeeds once the role becomes visible

#### Scenario: Permission error is not retried
- **WHEN** applying the S3 bucket policy fails with a 403 permission error
- **THEN** the operation fails immediately without retrying

#### Scenario: Persistent propagation failure gives clear guidance
- **WHEN** the bucket policy still cannot be applied after retries because the role is not visible
- **THEN** the user sees a message explaining the IAM propagation delay and advising a re-run, not a raw S3 exception

### Requirement: Packer SSH access is scoped to the developer's IP

The Packer AMI-build security group MUST allow SSH only from the developer's own public IP (a `/32`), not from `0.0.0.0/0`. This matches the cluster path and avoids managed-account governance tools (which revoke world-open SSH rules) stripping the rule out from under a build. The developer's public IP MUST be resolved through a single shared service used by both the cluster and Packer paths.

#### Scenario: Packer security group restricts SSH to the developer IP
- **WHEN** AMI-build infrastructure is created or ensured
- **THEN** the security group's SSH ingress rule allows only the developer's public IP `/32`, not `0.0.0.0/0`

### Requirement: Instance role supports SSM Session Manager

The cluster instance role (`EasyDBLabEC2Role`) MUST carry an inline Session Manager policy
granting `ssm:UpdateInstanceInformation`, `ssmmessages:CreateControlChannel`,
`ssmmessages:CreateDataChannel`, `ssmmessages:OpenControlChannel` and
`ssmmessages:OpenDataChannel`, regardless of the profile's SSH transport, so that any cluster node
or AMI builder can be reached over SSM Session Manager. The role MUST NOT be given the managed
`AmazonSSMManagedInstanceCore` policy, which also grants Parameter Store reads on every parameter.

#### Scenario: New role receives the SSM policy

- **GIVEN** a profile whose instance role does not yet exist
- **WHEN** setup creates the role
- **THEN** the Session Manager inline policy is put on it

#### Scenario: Existing role receives the SSM policy on up

- **GIVEN** an instance role created before this policy was required
- **WHEN** the user runs `up`
- **THEN** the Session Manager inline policy is put on the role before instances are launched
- **AND** putting it again when already present succeeds

#### Scenario: Existing role receives the SSM policy before an AMI build

- **GIVEN** an instance role that is otherwise valid but lacks the Session Manager inline policy
- **WHEN** the user runs `build-base` or `build-cassandra`
- **THEN** the Session Manager inline policy is put on the role before the builder instance launches

### Requirement: Profile setup offers the SSH transport

The profile setup workflow MUST let the user choose the SSH transport (`direct` or `ssm`), default
`direct`, and the profile display MUST show the configured transport.

#### Scenario: User selects SSM during setup

- **GIVEN** a user running profile setup
- **WHEN** they answer `ssm` to the SSH transport prompt
- **THEN** the profile's SSH transport is saved as `ssm`

#### Scenario: Unrecognized transport is rejected

- **GIVEN** a user running profile setup
- **WHEN** they answer the SSH transport prompt with a value other than `direct` or `ssm`
- **THEN** the value is rejected and the user is asked again

#### Scenario: Unrecognized saved transport

- **GIVEN** a profile file whose saved SSH transport is neither `direct` nor `ssm`
- **WHEN** any command loads the profile
- **THEN** loading fails with an error naming the bad value and the valid choices
- **AND** profile setup reports the bad value, keeps the profile's other values, and asks for the transport again

#### Scenario: Profile display shows the transport

- **GIVEN** a configured profile
- **WHEN** the user displays the profile
- **THEN** the SSH transport is shown

### Requirement: A profile records exactly one destination

Each profile SHALL record exactly one destination: the place its clusters run, with that
destination's settings and credentials.  The destinations a new profile may pick SHALL be the
enabled ones (see "Preview destinations are enabled by name"); with no preview named, only AWS is
enabled.  No command option SHALL pick or override the destination; a different destination needs a
different profile.

#### Scenario: A new profile names its destination

- **GIVEN** a profile name with no profile file, and one enabled destination
- **WHEN** the user runs `easy-db-lab profile setup` and completes it
- **THEN** setup states the destination (`Destination: AWS`) before it asks for credentials, without asking the user to choose
- **AND** the saved profile records the AWS destination with its region and credentials

#### Scenario: A new profile picks one of several destinations

- **GIVEN** a profile name with no profile file, and more than one enabled destination
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** setup asks which destination, listing each one's type and name and marking previews
- **AND** a blank answer picks the first complete destination, and setup states the one picked
- **AND** an answer that names no enabled destination is reported and asked again, at most 3 times, after which setup fails and saves nothing

#### Scenario: Re-running setup keeps the destination

- **GIVEN** a completed profile
- **WHEN** the user runs `easy-db-lab profile setup` again
- **THEN** setup reviews that profile's destination settings and does not offer another destination
- **AND** it does not read the preview gate, so a profile on a preview destination is reviewed whatever `EASY_DB_LAB_PREVIEW_DESTINATIONS` holds

#### Scenario: A profile that names no destination type picks one

- **GIVEN** a `profile.yaml` whose `destination` names no `type`, or an interrupted earlier `settings.yaml`
- **WHEN** the user runs `easy-db-lab profile setup`
- **THEN** a `profile.yaml` with no destination type picks a destination as a new profile does, and an earlier `settings.yaml` runs the AWS setup
- **AND** setup keeps the values the file holds and saves a whole destination

#### Scenario: A destination's setup runs apart from the rest of the CLI

- **GIVEN** a destination whose plugin binds objects for its setup
- **WHEN** the user runs `easy-db-lab profile setup` for that destination
- **THEN** its objects live only while its setup runs, and are closed when it returns or fails
- **AND** a destination's setup that binds an object the CLI provides to every setup (the prompter, the setup prompts, the profile store, the event bus, the context, the process environment, the external-address lookup) fails, naming the destination and the type, and changes nothing else

### Requirement: Preview destinations are enabled by name

A destination whose target is not complete (a preview) SHALL be offered by `profile setup` and accepted by `init` only when the `EASY_DB_LAB_PREVIEW_DESTINATIONS` variable names its type, or holds `all`.  The variable SHALL be a comma-separated list; entries are trimmed, empty entries are ignored, and a type matches exactly.  The variable SHALL be read only where the gate is consulted: the list a new-profile `profile setup` offers, and `init` on a preview destination.  There, an entry that names no known type SHALL fail, naming the entry and the known types.  When no destination is enabled, a new-profile `profile setup` SHALL fail, naming the variable and the preview types, and save nothing.  Every complete destination SHALL be enabled whatever the variable holds: `init` on a complete destination SHALL NOT read the variable, so an unknown entry never fails it.  Only a new-profile `profile setup` and `init` SHALL read the variable.

#### Scenario: Init on a preview the gate does not name

- **GIVEN** a profile on a preview destination, and `EASY_DB_LAB_PREVIEW_DESTINATIONS` does not name it
- **WHEN** the user runs `easy-db-lab init`
- **THEN** `init` fails, naming the destination and the variable, before it checks an option or writes a file
- **AND** the workspace keeps the binding the CLI wrote before `init` ran, its only new file

#### Scenario: Init on a complete destination ignores the gate

- **GIVEN** a profile on a complete destination, and `EASY_DB_LAB_PREVIEW_DESTINATIONS` holds an entry that names no known type
- **WHEN** the user runs `easy-db-lab init`
- **THEN** `init` passes the gate and does not read the variable

#### Scenario: Init on a destination whose init is not built yet

- **GIVEN** a profile on an enabled destination whose `init` is not available yet
- **WHEN** the user runs `easy-db-lab init`
- **THEN** `init` fails, saying the destination is not available yet and that profile setup works now, before it checks an option or writes a file
- **AND** the workspace keeps the binding the CLI wrote before `init` ran, its only new file

#### Scenario: Other commands do not read the gate

- **GIVEN** a profile on a preview destination, with the variable unset or holding an unknown type
- **WHEN** the user runs a command other than a new-profile `profile setup` or `init`
- **THEN** the command does not fail because of the variable

#### Scenario: A file system that cannot keep the profile owner-only stops the save

- **GIVEN** the profile directory is on a file system with no POSIX permissions
- **WHEN** any command saves the profile
- **THEN** the save fails, names the profile file, says the file system cannot make it owner-only, and says to put the profile directory on a file system with POSIX permissions
- **AND** no profile file is written

#### Scenario: Every command that needs a profile still requires one

- **GIVEN** a profile name with no profile file
- **WHEN** the user runs any command that requires a profile
- **THEN** the interactive profile setup runs first, as before

### Requirement: The AWS EKS destination sets up its credentials and account bucket

The AWS EKS destination (type `aws-eks`, name `AWS EKS`) SHALL be a preview whose `init`, `up`,
`status` and `down` work (see the managed-target requirements of `cluster-lifecycle`).  Its setup SHALL ask only the region and the credentials, check them with STS, and
offer to print the IAM policies it needs (`EasyDBLabEC2`, `EasyDBLabIAM` and `EasyDBLabEKS`).  It
SHALL NOT ask the email (the shared part asks it), an SSH transport, a key pair, an AMI, or the
AxonOps and Tailscale settings, because its nodes are not VMs.  It SHALL save the profile, with a
blank bucket, before it creates any resource, then create the account bucket with the marker,
profile and `Owner` tags and no bucket policy, and save its name.  `profile show` SHALL show the
region, the credentials' form and the bucket, or `(not made yet)` for a blank one.

#### Scenario: A new EKS profile asks only the region and credentials

- **GIVEN** `EASY_DB_LAB_PREVIEW_DESTINATIONS=aws-eks` and a profile name with no profile file
- **WHEN** the user picks `aws-eks` and completes setup
- **THEN** setup asks the email, the region, the credentials and the policy offer, and nothing else
- **AND** the saved profile holds the region, the credentials and the new bucket, tagged with the email as `Owner`

#### Scenario: Re-running setup on an EKS profile

- **GIVEN** a saved EKS profile
- **WHEN** the user runs `easy-db-lab profile setup` again
- **THEN** setup checks the saved credentials with STS and asks for them again only when STS rejects them
- **AND** a blank bucket is created, and an existing one gets the marker tags and the current email as `Owner`

#### Scenario: An EKS profile with new credentials or overwritten keeps only a bucket its account owns

- **GIVEN** a saved EKS profile with an account bucket
- **WHEN** setup saves new credentials for it, or `profile setup --overwrite` replaces it with another EKS profile
- **THEN** the bucket is kept and re-tagged when the region is unchanged and the new credentials' account owns it
- **AND** otherwise the profile gets a new bucket, and the old bucket is left as it is

### Requirement: Earlier profile files migrate silently

The first command that loads a profile SHALL convert an earlier flat-format file, when the profile has
no file in the current format, into a new file in the current format.
The conversion SHALL print nothing.  It SHALL keep every setting the earlier file held: email,
region, key pair name, account bucket, SSH transport, the AWS credentials (an AWS CLI profile name,
or an access key and secret), and the Tailscale and AxonOps values.  When the earlier file names both
an AWS CLI profile and an access key, the AWS CLI profile SHALL be kept.

The conversion SHALL NOT write, move or delete the earlier file, so a build from an earlier release
keeps working on the same profile.  The new file SHALL be written whole, never left half written,
and SHALL be readable by its owner only.

#### Scenario: Earlier file is converted on first load

- **GIVEN** a profile with only an earlier-format file holding email, region, key pair, bucket and an AWS CLI profile name
- **WHEN** the user runs any command that loads the profile
- **THEN** the command runs with those settings and prints nothing about the conversion
- **AND** a current-format file now exists and holds the same settings
- **AND** the earlier file is unchanged, byte for byte

#### Scenario: Earlier file with no credentials is not converted

- **GIVEN** a profile with only an earlier-format file that holds neither an AWS CLI profile name nor an access key and secret
- **WHEN** the user runs a command that requires a profile
- **THEN** the profile reads as not set up and profile setup runs, prefilled with the values the file holds

#### Scenario: Earlier file with an unrecognized SSH transport

- **GIVEN** a profile with only an earlier-format file whose saved SSH transport is neither `direct` nor `ssm`
- **WHEN** any command loads the profile
- **THEN** loading fails with an error naming the bad value and the valid choices
- **AND** profile setup reports the bad value, keeps the file's other values, and asks for the transport again

#### Scenario: Current-format file with an unrecognized SSH transport

- **GIVEN** a profile whose current-format file has an SSH transport that is neither `direct` nor `ssm`
- **WHEN** any command loads the profile
- **THEN** loading fails with an error naming the bad value and the valid choices
- **AND** profile setup reports the bad value, keeps the file's other values, and asks for the transport again

#### Scenario: A half-configured optional feature stays off and keeps its value

- **GIVEN** an earlier file that sets the Tailscale client id but not its secret
- **WHEN** the profile is converted
- **THEN** the converted profile keeps the client id and has Tailscale disabled, as the earlier file did

### Requirement: One account bucket per profile

Every operation that needs the profile's account bucket or key pair name SHALL read it from the saved
profile at the time it runs, including operations that started before the value was saved.  When the
profile names no bucket, the first such operation SHALL create one and save it to the profile, and
every later operation in the same or another command SHALL use that bucket.  A save SHALL change only
the setting it names and keep every value another command saved.

#### Scenario: A bucket created during setup is used by the image build in the same run

- **GIVEN** a new profile that names no account bucket and no key pair
- **WHEN** profile setup creates the key pair and the bucket and then builds the machine image
- **THEN** the image build uses that bucket and that key pair

#### Scenario: Two commands saving different settings keep both

- **GIVEN** two commands running at once on one profile
- **WHEN** one saves a new key pair name and the other saves a new account bucket
- **THEN** the saved profile holds both values

#### Scenario: Two operations in one command share one new bucket

- **GIVEN** a profile that names no account bucket
- **WHEN** one command runs two operations that each need the account bucket
- **THEN** exactly one bucket is created
- **AND** the profile names that bucket

### Requirement: Profile setup checks the region and creates the key pair

Profile setup SHALL accept only a region the AWS SDK knows, and SHALL create the EC2 key pair as today. The key-pair creation SHALL live in the AWS services layer, not in the user configuration model.

#### Scenario: Unknown region is asked for again

- **GIVEN** a region the AWS SDK does not know, such as a blank or misspelt name, entered or saved in the profile
- **WHEN** profile setup reaches the credential check
- **THEN** it reports that the region is not an AWS region, before any AWS call
- **AND** the next attempt asks for the region again

#### Scenario: Unknown region on every attempt

- **GIVEN** an unknown region on every attempt of the credential retry loop
- **WHEN** the last attempt ends
- **THEN** profile setup fails, naming the region, and makes no AWS call

#### Scenario: Valid region creates the key pair

- **GIVEN** a valid region
- **WHEN** profile setup reaches the key-pair step
- **THEN** it creates the key pair and saves the private key as today

### Requirement: Setup classifies credential failures like any command

Profile setup's credential check SHALL classify an AWS failure with the same provider error handler as command failures: credentials errors show the credentials guidance, and permission errors show the IAM policy guidance.

#### Scenario: Setup with expired SSO credentials

- **GIVEN** an SSO-backed profile whose session has expired
- **WHEN** profile setup validates credentials
- **THEN** it shows the credentials guidance once, not the permission guidance

