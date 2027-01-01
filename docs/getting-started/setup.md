# Setup

This guide walks you through the initial setup of easy-db-lab, including AWS credentials configuration, IAM policies, and AMI creation.

## Overview

The `profile setup` command handles all initial configuration interactively. It will:

1. Collect your email and AWS credentials
2. Validate your AWS access
3. Create necessary AWS resources (key pair, IAM roles, Packer VPC)
4. Build or validate the required AMI

## Prerequisites

Before running setup:

- **AWS Account**: An AWS account with appropriate permissions (see [IAM Policies](#step-2-getting-iam-policies) below)
- **Java 21+**: Required to run easy-db-lab
- **Docker**: Required only if building custom AMIs

## Step 1: Run Setup Profile

Run the interactive setup:

```bash
easy-db-lab profile setup
```

The setup wizard will prompt you for:

| Prompt | Description | Default |
|--------|-------------|---------|
| Email | Used to tag AWS resources for ownership | (required) |
| AWS Region | Region for your clusters | us-west-2 |
| AWS Profile name | Named AWS profile to authenticate with — press Enter to enter credentials manually instead | (manual) |
| AWS Access Key | Your AWS access key ID (only asked if no profile name was given) | (required) |
| AWS Secret Key | Your AWS secret access key (only asked if no profile name was given) | (required) |
| AxonOps Org | Optional: AxonOps organization name | (skip) |
| AxonOps Key | Optional: AxonOps API key | (skip) |
| SSH transport | How SSH reaches cluster nodes: `direct` (public IP, port 22) or `ssm` (tunneled through AWS SSM Session Manager, for networks that block outbound port 22 — see [SSH over SSM Session Manager](../user-guide/network-connectivity.md#ssh-over-ssm-session-manager)) | direct |

```admonish note
The AWS profile name is asked **first**. If you provide one, the access key and secret prompts are skipped — easy-db-lab resolves credentials through that profile (including [AWS SSO](#using-aws-sso-iam-identity-center) profiles). Static access keys are only collected when you leave the profile name blank.
```

`profile setup` validates your credentials against AWS immediately (and then provisions resources), so your credentials must be usable **before** you run it. For static keys this is automatic; for an SSO profile, run `aws sso login` first (see below).

### Choosing a profile

`profile setup` creates a profile that does not exist yet, so it also sets up a second AWS account: run it with `--name`.

```bash
easy-db-lab profile setup --name lab
```

Setup never changes your default profile. When the profile it set up is not the default, it prints the command that makes it the default:

```bash
easy-db-lab profile use --global lab
```

`profile use --global` (or `--default`) writes the name to `~/.easy-db-lab/default-profile`. Without `--global`, `profile use <name>` binds the current directory to the profile instead: it writes the directory's `state.local.json`. Both accept only a saved profile; for any other name they list the saved ones.

Every command picks its profile once, when it starts, from the first of these that names one:

1. The `EASY_DB_LAB_PROFILE` environment variable (an empty value counts as unset)
2. The workspace's `state.local.json`, which `init`, `profile use <name>` and a VPC restore write
3. `~/.easy-db-lab/default-profile`, which `profile use --global` writes
4. The built-in `default`

`profile setup --name <name>` sets up `<name>`, whatever these name, and binds no directory. An `EASY_DB_LAB_PROFILE` value that is not a valid profile name still stops it at start; unset the variable first.

`profile show` names the source it used (`Profile:   lab (from state.local.json)`). A file that cannot be read is skipped, and `profile show` names it with the way to fix it. In a workspace that holds a cluster, `profile show` also names a missing or broken `state.local.json`, whatever chose the active profile. The REPL keeps the profile it started with until you restart it.

A cluster workspace remembers the profile and the region `init` ran with: `state.local.json` names the profile, and `state.json` records the region as `target.location`. Only `state.json` is backed up, because a profile name is local to your machine. Every command except `clean`, `version`, `help`, `profile show`, `profile setup`, `profile use`, `socks stop` and `kit list` refuses to run in that workspace with another active profile, or after the profile's region changed, and names both sides and where the active profile came from. It also refuses to run when the active profile's file, `state.local.json`, or a `default-profile` the choice depends on cannot be read, naming the file, why it failed and what to do about it. A workspace's profile never changes, because another profile can be another account. A directory is bound once its `state.local.json` names a profile: `init` binds it when it runs (so `EASY_DB_LAB_PROFILE=lab easy-db-lab init` binds and runs in one command), and so do `profile use <name>` and a VPC restore. Nothing replaces a binding, and a failed `init` keeps it. Only `clean` removes it; `init --clean` keeps it. In a directory with no `state.json`, `clean` deletes only the files easy-db-lab writes there without a cluster, and never `env.sh`, `kubeconfig`, `sshConfig` or a directory such as `k8s/`; `init` refuses those files, so move them or use a new directory. A missing or broken `state.local.json` in such a workspace stops every command; restore it as `{"profile": "<name>"}` with the profile the workspace was set up with. Do not delete it, and do not run `clean`, which would leave a live cluster with no state. When a command needs a profile that is not set up, it says which profile, where its name came from and which profiles are saved, then starts setup. This includes `init --clean`, which checks for live infrastructure with the active profile: switch back to the workspace's profile to clean it. The workspace is checked first: a command never starts setup for a profile the workspace refuses, such as an `EASY_DB_LAB_PROFILE` that names another profile than `state.local.json`. Setup reads secret keys from an interactive terminal; with no terminal (input from a pipe or a file), it stops, names the prompt and exits non-zero, and you run `easy-db-lab profile setup --name <name>` in a terminal. The restore from a VPC (`EASY_DB_LAB_RESTORE_VPC`) runs before a command that is not target-less (the list above). A workspace restored this way is bound to the active profile, and the restore fails without changing the workspace when the backed-up cluster is in another region than the profile's: restore it with a profile in the backup's region. A restore into a directory bound to another profile fails before it looks up the VPC and changes nothing.

```admonish note
A profile counts as set up only when it can authenticate **and** holds a key pair and an S3 bucket. If one of those is blank, `profile setup` runs the full setup again: it keeps the values the profile already has, asks only for what is missing (it does not ask again for an AWS profile name the profile already holds), and creates the missing key pair, IAM roles, bucket and Packer VPC, then reviews the optional AxonOps and Tailscale fields with their saved values as defaults. A profile that has everything only offers to update the SSH transport and the optional AxonOps and Tailscale fields. A new profile on a VM target asks no AxonOps or Tailscale question; it prints the Tailscale instructions, and a second `profile setup` run reviews those settings. A saved email changes only through `profile setup --overwrite`. If setup stops after it created the key pair or the bucket, run `profile setup` again: it keeps what the profile already holds and creates the rest. To redo a profile from scratch, run `profile setup --overwrite`; it warns first that changing the destination or region makes commands in workspaces bound to the profile refuse to run, and asks you to confirm. If the S3 ownership check of the saved bucket fails with a transient error, setup stops and the old profile stays unchanged; run it again.
```

### What Gets Created

During setup, the following AWS resources are created:

- **EC2 Key Pair**: For SSH access to instances
- **IAM Role**: For instance permissions (`EasyDBLabEC2Role`), including a minimal inline Session Manager policy so every node can be reached over SSM Session Manager
- **Packer VPC**: Infrastructure for building AMIs
- **AMI** (if needed): Takes 10-15 minutes to build

### Configuration Location

Your profile is saved to:

```
~/.easy-db-lab/profiles/default/profile.yaml
```

The file is readable only by you (mode 0600). A profile has one destination: where its clusters
run. When setup creates a profile and only one destination is enabled, it prints that destination
(`Destination: AWS`), after the welcome text, and does not ask. AWS is the only complete destination today.

Destinations that are still being built are previews. Setup offers a preview, and `init` accepts
one, only when `EASY_DB_LAB_PREVIEW_DESTINATIONS` names its type. The value is a comma-separated
list of types, or `all`. Where the variable is read, an entry that names no known type stops the
command and lists the known types. `init` on a complete destination does not read it. With more than one enabled destination, setup asks which one to use; press Enter to pick
the first complete one. Setup asks at most 3 times. Re-running setup on a saved profile, and every
command other than `init`, ignore the variable.

```bash
EASY_DB_LAB_PREVIEW_DESTINATIONS=<type> easy-db-lab profile setup --name preview
```

`init` on a preview destination that is not named fails before it writes anything. So does `init`
on a destination whose `init` is not available yet; profile setup works for it already.

The AWS EKS destination (`aws-eks`) is a preview. Its setup asks your email, the region and the
credentials, checks them, and creates the profile's account bucket. It asks no SSH, key pair, AMI,
AxonOps or Tailscale question. Its policy offer prints the EC2, IAM and EKS policies. `init`, `up`,
`status` and `down` on it make and remove an EKS cluster; see [AWS EKS](../user-guide/eks-target.md).

```bash
EASY_DB_LAB_PREVIEW_DESTINATIONS=aws-eks easy-db-lab profile setup --name eks
```

```yaml
email: "you@example.com"
destination:
  type: "aws"
  location:
    region: "us-west-2"
  credentials:
    type: "aws-profile"      # or "access-key", with accessKeyId and secretAccessKey
    name: "my-sso-profile"
  keyName: "easy-db-lab-..."
  accountBucket: "easy-db-lab-..."
  sshTransport: "direct"     # or "ssm"
tailscale:                   # optional
  clientId: "..."
  clientSecret: "..."
  tag: "tag:easy-db-lab"
axonOps:                     # optional
  org: "..."
  key: "..."
```

A profile made by an earlier release is stored in `settings.yaml`. The first command that reads it
converts it to `profile.yaml` without asking and without output. `settings.yaml` is left in place
and never changed, so an earlier release can still read it; changes made after the conversion are
saved only to `profile.yaml`.

```admonish tip
Set up a different profile with `profile setup --name <name>`, and make it the default with `profile use --global <name>`, or bind one directory to it with `profile use <name>`. See [Choosing a profile](#choosing-a-profile).
```

### Using AWS SSO (IAM Identity Center)

If your AWS access is provisioned through AWS SSO (IAM Identity Center) rather than long-lived access keys, easy-db-lab authenticates through a named AWS profile backed by an SSO session. You do **not** copy temporary credentials out of the AWS access portal — the tool resolves them automatically from your SSO login.

```admonish warning
The AWS access portal's "Command line or programmatic access" panel gives you a temporary access key, secret, **and session token**. Do not use these with easy-db-lab. The static-credential path has no field for a session token, so those credentials will not work. Use the SSO profile flow below instead.
```

**1. Define an SSO profile** in `~/.aws/config`:

```ini
[sso-session my-sso]
sso_start_url = https://my-company.awsapps.com/start
sso_region = us-east-1
sso_registration_scopes = sso:account:access

[profile edl]
sso_session = my-sso
sso_account_id = 123456789012
sso_role_name = YourRoleName
region = us-west-2
```

**2. Log in** to start an SSO session (this opens a browser):

```bash
aws sso login --profile edl
```

**3. Run `profile setup`** and enter `edl` when prompted for the AWS profile name (leave the access key and secret blank):

```bash
easy-db-lab profile setup
```

```admonish important
Run `aws sso login` **before** `profile setup`. It validates and provisions against AWS immediately, so it needs an active SSO session. This first-time `aws sso login` → `profile setup` sequence is only needed once.
```

#### Day-to-day usage

After the one-time setup, you do **not** sign in for every command. An `aws sso login` session lasts for hours (your organization sets the exact window), and easy-db-lab resolves and refreshes credentials from it automatically:

```bash
# Once per work session (e.g. each morning), or whenever the session expires:
aws sso login --profile edl

# Then run commands freely — no per-command authentication:
easy-db-lab up
easy-db-lab cassandra start
easy-db-lab down --auto-approve
```

When the session expires, the next command fails with an authentication error directing you to log in again. Re-run `aws sso login --profile edl` and continue.

```admonish note
For operations that run longer than your SSO session window (e.g. an unattended overnight benchmark), the session can expire mid-run and a later AWS call may fail. For interactive, command-by-command use this does not come up.
```

## Step 2: Getting IAM Policies

If you need to request permissions from your AWS administrator, use the `show-iam-policies` command to display the required policies with your account ID populated:

```bash
easy-db-lab show-iam-policies
```

This displays five policies:

| Policy | Purpose |
|--------|---------|
| EC2 | Create/manage EC2 instances, VPCs, security groups; open SSM Session Manager sessions to cluster instances |
| IAM | Create instance roles and profiles |
| EMR | Create Spark clusters (optional) |
| OpenSearch | Create OpenSearch domains (optional) |
| EKS | Create EKS clusters, their `edl-eks-*` roles and node networking (the AWS EKS preview only) |

### Filter by Policy Name

To show a specific policy:

```bash
easy-db-lab show-iam-policies ec2    # Show EC2 policy only
easy-db-lab show-iam-policies iam    # Show IAM policy only
easy-db-lab show-iam-policies emr    # Show EMR policy only
easy-db-lab show-iam-policies opensearch    # Show the OpenSearch policy only
easy-db-lab show-iam-policies eks    # Show the EKS policy only
```

### Applying the Policies

Create each policy as a customer-managed policy, and attach all five to one IAM user, group, or role. The policy names are `EasyDBLabEC2`, `EasyDBLabIAM`, `EasyDBLabEMR`, `EasyDBLabOpenSearch` and `EasyDBLabEKS`. Run these steps with an AWS profile that can manage IAM.

```admonish warning
Inline policies have a 5,120 byte limit which may not fit all the policies. Use managed policies instead.
```

```admonish note
`show-iam-policies` gets the account ID from the credentials of your easy-db-lab profile, not from the AWS profile you give the AWS CLI. Make sure that both point to the same AWS account. If you have no easy-db-lab profile yet, the command runs `profile setup` first.
```

#### With `bin/set-policies`

If you have a source checkout, use `bin/set-policies`. Run `./gradlew installDist` first, because the script calls `bin/easy-db-lab`. The script creates the five managed policies and attaches them to the target you name:

```bash
bin/set-policies --user-name easy-db-lab --profile <admin-profile>
```

| Option | Environment variable | Description |
|--------|----------------------|-------------|
| `--user-name <name>` | `ECL_USER_NAME` | Attach the policies to an IAM user |
| `--group-name <name>` | `ECL_GROUP_NAME` | Attach the policies to an IAM group |
| `--role-name <name>` | `ECL_ROLE_NAME` | Attach the policies to an IAM role |
| `--profile <profile>` | `ECL_PROFILE` or `AWS_PROFILE` | AWS CLI profile to run the IAM calls with |
| `--dry-run` | `ECL_DRY_RUN=true` | Show the AWS CLI calls without making them |

Give exactly one of `--user-name`, `--group-name` and `--role-name`. Before it changes anything, the script fetches all five policies and checks that each one is valid JSON and names only the account of `--profile`. If a check fails, the script stops and changes nothing. The script stops with an error if an attach fails. At the end, it checks that all five policies are attached to the target.

You can run the script again at any time. If a policy already exists, the script creates a new default version of it from the current output of `show-iam-policies`. This updates the policies after you upgrade easy-db-lab.

#### Without a Source Checkout

If you installed with Homebrew, you do not have `bin/set-policies`. Do the same steps with the AWS CLI. For each policy, write its JSON to a file, create the managed policy, and attach it. This example applies the EC2 policy to the user `easy-db-lab`:

```bash
easy-db-lab show-iam-policies ec2 > EasyDBLabEC2.json
aws iam create-policy --policy-name EasyDBLabEC2 \
  --policy-document file://EasyDBLabEC2.json --profile <admin-profile>
aws iam attach-user-policy --user-name easy-db-lab \
  --policy-arn arn:aws:iam::<account-id>:policy/EasyDBLabEC2 --profile <admin-profile>
```

Repeat these commands for `iam` (`EasyDBLabIAM`), `emr` (`EasyDBLabEMR`), `opensearch` (`EasyDBLabOpenSearch`) and `eks` (`EasyDBLabEKS`). To attach the policies to a group, use `aws iam attach-group-policy --group-name <group>` instead of `attach-user-policy`.

If a policy already exists, `create-policy` fails. To update it, create a new default version:

```bash
aws iam create-policy-version --set-as-default \
  --policy-arn arn:aws:iam::<account-id>:policy/EasyDBLabEC2 \
  --policy-document file://EasyDBLabEC2.json --profile <admin-profile>
```

```admonish note
A managed policy can have at most five versions. If a policy has five versions, delete the oldest non-default version with `aws iam delete-policy-version` before you create a new one. `bin/set-policies` does this for you.
```

### Creating a Dedicated IAM User

You can run easy-db-lab as a dedicated IAM user with access keys. Run these steps with an AWS profile that can manage IAM. The examples use the user name `easy-db-lab`.

1. Create the user:

    ```bash
    aws iam create-user --user-name easy-db-lab --profile <admin-profile>
    ```

2. Create and attach the five policies. Use `bin/set-policies --user-name easy-db-lab --profile <admin-profile>`, or do the [steps without a source checkout](#without-a-source-checkout).

3. Make sure that all five policies are attached. The output must list `EasyDBLabEC2`, `EasyDBLabIAM`, `EasyDBLabEMR`, `EasyDBLabOpenSearch` and `EasyDBLabEKS`.

    ```bash
    aws iam list-attached-user-policies --user-name easy-db-lab --profile <admin-profile>
    ```

4. Create an access key for the user:

    ```bash
    aws iam create-access-key --user-name easy-db-lab --profile <admin-profile>
    ```

    AWS shows the secret access key only once, in this output. Copy it now. If you lose it, create a new access key.

5. Store the access key and secret in a named AWS profile:

    ```bash
    aws configure --profile <easy-db-lab-profile>
    ```

6. Run `easy-db-lab profile setup`. When it asks for the AWS profile name, enter `<easy-db-lab-profile>`. The access key and secret prompts are then skipped. Alternatively, leave the profile name blank and enter the access key and secret at the prompts.

### Recommended IAM Setup

For teams with multiple users, we recommend attaching the managed policies to an IAM group:

1. **Create an IAM group** (e.g., "EasyDBLabUsers"):

    ```bash
    aws iam create-group --group-name EasyDBLabUsers --profile <admin-profile>
    ```

2. **Create and attach the policies** to the group:

    ```bash
    bin/set-policies --group-name EasyDBLabUsers --profile <admin-profile>
    ```

    If you have no source checkout, do the [steps without a source checkout](#without-a-source-checkout) with `aws iam attach-group-policy`.

3. **Add users** to the group:

    ```bash
    aws iam add-user-to-group --group-name EasyDBLabUsers --user-name <user> --profile <admin-profile>
    ```

To check the attached policies, run `aws iam list-attached-group-policies --group-name EasyDBLabUsers --profile <admin-profile>`.

## Step 3: Build Custom AMI (Optional)

If setup couldn't find a valid AMI for your architecture, or if you want to customize the base image, build one manually:

```bash
easy-db-lab build-image
```

### Build Options

| Option | Description | Default |
|--------|-------------|---------|
| `--arch` | CPU architecture (AMD64 or ARM64) | AMD64 |
| `--region` | AWS region for the AMI | (from profile) |

### Examples

```bash
# Build AMD64 AMI (default)
easy-db-lab build-image

# Build ARM64 AMI for Graviton instances
easy-db-lab build-image --arch ARM64

# Build in specific region
easy-db-lab build-image --region eu-west-1
```

```admonish note
Building an AMI takes approximately 10-15 minutes. Docker must be installed and running.
```

The whole build runs in its `--region`. It sets up the `easy-db-lab-packer` VPC, subnet and
security group there on first use. When that region is not your profile's, your profile's key pair
does not exist there, so the build imports your profile's public key into the build region as a key
pair of its own, `easy-db-lab-build-<build id>`, and deletes it when the build ends. A build
instance kept with `--keep-on-error` therefore still accepts your profile's `secret.pem`; the build
prints its path.

If your profile's SSH transport is `ssm`, AMI builds reach the build instance over SSM Session
Manager too, in the build region. The first such build also builds a local Packer image with the Session Manager plugin
added. A build that loses its session runs again on a new build instance, up to 3 attempts (see
[AMI builds](../user-guide/network-connectivity.md#ami-builds)).

## Environment Variables

| Variable | Description | Default |
|----------|-------------|---------|
| `EASY_DB_LAB_USER_DIR` | Override configuration directory; a relative path resolves against the current directory | `~/.easy-db-lab` |
| `EASY_DB_LAB_PROFILE` | Use a named profile; wins over the workspace's profile and the default (see [Choosing a profile](#choosing-a-profile)) | (the workspace's profile, then `profile use --global`, then `default`) |
| `EASY_DB_LAB_INSTANCE_TYPE` | Default database instance type for `init` | `i7i.xlarge` |
| `EASY_DB_LAB_STRESS_INSTANCE_TYPE` | Default application (stress) instance type | `c8id.2xlarge` |
| `EASY_DB_LAB_AMI` | Override AMI ID | (auto-detected) |

## Verify Installation

After setup completes, verify by running:

```bash
easy-db-lab
```

You should see the help output with available commands.

## When an AWS Command Fails

A failed command prints one message that says what went wrong and what to do, instead of a raw error chain.

**Credentials are missing, expired or invalid.** The message begins `AWS credentials are missing, expired or invalid.` and ends with:

```text
Run: easy-db-lab profile setup. If you use SSO with the AWS CLI, log in again with: aws sso login (add --profile and your profile name if it is not the default), and check with: aws sts get-caller-identity
```

**AWS denied permission.** The message begins `AWS denied permission for this operation.` and names the lab IAM policy that covers the failing service, for example:

```text
If this is missing permissions on your AWS user, attach the EasyDBLabEC2 IAM policy (print it with: easy-db-lab show-iam-policies EasyDBLabEC2). An SCP or permissions boundary can also deny the request.
```

For S3 the last sentence reads `A bucket policy, SCP or KMS key policy can also deny the request.` A denial from STS names no policy, because its only call, `GetCallerIdentity`, needs no IAM permission. That message points at a service control policy, permissions boundary or session policy instead. See [Step 2](#step-2-getting-iam-policies) to print and attach the policies.

**Docker is not running.** A failure to reach Docker says so, and asks you to check that Docker is running and run the command again.

**Anything else.** The message lists the exception and each cause in turn. The full details are in `logs/info.log`.

## Next Steps

Once setup is complete, follow the [Tutorial](../user-guide/tutorial.md) to create your first cluster.
