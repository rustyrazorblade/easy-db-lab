packer {
  required_plugins {
    amazon = {
      version = ">= 1.2.8"
      source  = "github.com/hashicorp/amazon"
    }
  }
}

variable "arch" {
  type = string
  default = "amd64"
}

variable "region" {
  type = string
  default = "us-west-2"
}

variable "release_version" {
   type    = string
   default = ""
}

# The account S3 bucket for the download and apt cache. The first provisioner writes it to
# /etc/edl-cache.env, which the cache library baked into the base AMI reads.
variable "s3_bucket" {
  type    = string
  default = ""
}

# The user's AWS keypair and local private key, so the build instance is reachable via SSH with
# their own key (e.g. when left up by --keep-on-error / -on-error=abort).
variable "ssh_keypair_name" {
  type    = string
  default = ""
}

variable "ssh_private_key_file" {
  type    = string
  default = ""
}

# "session_manager" when the profile tunnels SSH over SSM Session Manager (its `ssm` SSH transport),
# so the build needs no inbound port 22 from this machine. Empty keeps Packer's default interface.
variable "ssh_interface" {
  type    = string
  default = ""
}

# How often Packer sends an SSH keepalive to the builder, and how long one SSH read or write may
# wait before Packer drops the connection. easy-db-lab passes both from AwsConstants.Packer. A live
# stream answers a keepalive every interval, so a quiet script never reaches the timeout; a dead
# stream (an SSM session that AWS still shows Connected but that carries no data) fails within it
# instead of hanging the build, and easy-db-lab runs a build that lost its session again.
variable "ssh_keep_alive_interval" {
  type    = string
  default = "10s"
}

variable "ssh_read_write_timeout" {
  type    = string
  default = "2m"
}

# The marker tags put on the builder instance and its volumes, the AMI and its snapshots.  easy-db-lab passes them from
# Constants.Vpc.MARKER_TAGS (the new easy_db_lab key and the legacy easy_cass_lab key, which the
# IAM conditions match on), so the keys live in one place.  No default: a build without them
# would launch a builder the IAM conditions do not cover.
variable "marker_tags" {
  type = map(string)
}


locals {
  timestamp = regex_replace(timestamp(), "[- TZ:]", "")
  base_version = var.release_version != "" ? var.release_version : "*"
  version = var.release_version != "" ? var.release_version : local.timestamp
  instance_type = var.arch == "amd64" ? "c8i.2xlarge" : "c8g.2xlarge"


}

source "amazon-ebs" "ubuntu" {
  ami_name      = "rustyrazorblade/images/easy-db-lab-cassandra-${var.arch}-${local.version}"
  instance_type = local.instance_type
  region        = "${var.region}"
  # Instance profile so the build can read/write the account S3 download/apt cache.
  iam_instance_profile = "EasyDBLabEC2Role"
  source_ami_filter {
    filters = {
      name                = "rustyrazorblade/images/easy-db-lab-base-${var.arch}-${local.base_version}"
      root-device-type    = "ebs"
      virtualization-type = "hvm"
      # A parallel base bake can register a newer base AMI that is still pending; skip it.
      state = "available"
    }
    most_recent = true
    owners      = ["self"]
  }
  ssh_username         = "ubuntu"
  ssh_keypair_name     = var.ssh_keypair_name
  ssh_private_key_file = var.ssh_private_key_file
  # null leaves the argument unset, so direct-transport builds keep Packer's own default.
  ssh_interface        = var.ssh_interface != "" ? var.ssh_interface : null
  ssh_keep_alive_interval = var.ssh_keep_alive_interval
  ssh_read_write_timeout  = var.ssh_read_write_timeout

  # Use permanent VPC infrastructure created by PackerInfrastructureService
  vpc_filter {
    filters = {
      "tag:Name" = "easy-db-lab-packer"
    }
  }

  subnet_filter {
    filters = {
      "tag:Name" = "easy-db-lab-packer-subnet"
    }
    most_free = true
    random    = false
  }

  security_group_filter {
    filters = {
      "tag:Name" = "easy-db-lab-packer-sg"
    }
  }

  metadata_options {
    http_endpoint               = "enabled"
    http_tokens                 = "required"
    http_put_response_hop_limit = 2
  }

  run_tags        = var.marker_tags
  run_volume_tags = var.marker_tags
  tags            = var.marker_tags
  snapshot_tags   = var.marker_tags
  launch_block_device_mappings {
    device_name = "/dev/sda1"
    # Larger than 16 GiB to hold the base image plus multiple staged Cassandra versions.
    volume_size = 20
    volume_type = "gp3"
    delete_on_termination = true
  }
}

build {
  name    = "easy-db-lab"
  sources = [
    "source.amazon-ebs.ubuntu"
  ]

  # The cache library and AWS CLI are baked into the base AMI. Refresh the cache config for this
  # build and restore the apt archive cache from S3 before any apt installs run.
  provisioner "shell" {
    inline = [
      "echo 'EDL_S3_BUCKET=${var.s3_bucket}' | sudo tee /etc/edl-cache.env >/dev/null",
      "echo 'EDL_ARCH=${var.arch}' | sudo tee -a /etc/edl-cache.env >/dev/null",
      ". /usr/local/lib/edl-cache.sh && apt_cache_restore",
    ]
  }

  provisioner "shell" {
    script = "install/prepare_instance.sh"
  }

  # set up environment with PATH and aliases
  provisioner "file" {
    source = "environment"
    destination = "environment"
  }

  provisioner "shell" {
    inline = ["sudo mv environment /etc/environment"]
  }

  # catch all bin upload
  # just drop stuff you need in bin and the next 2 provisioners will take care of it
  provisioner "file" {
    source = "bin"
    destination = "/home/ubuntu/bin-cassandra"
  }
  provisioner "shell" {
    inline = [
      "rm -fv bin-cassandra/*.test.sh",
      "sudo mv -v bin-cassandra/* /usr/local/bin/",
      # Test scripts live next to the script under test but have no business on a node.
      "sudo rm -f /usr/local/bin/*.test.sh",
      "sudo chmod +x /usr/local/bin/*",
      "ls /usr/local/bin",
      "rmdir bin-cassandra"
    ]
  }


  provisioner "shell" {
    script = "install/install_cassandra_easy_stress.sh"
  }

  # No Cassandra version is baked: the CLI installs the version a cluster asks for at runtime.

  provisioner "shell" {
    inline = [
      "sudo mkdir -p /mnt/db1/cassandra/import",
      "sudo chown ubuntu:ubuntu /mnt/db1/cassandra/import"
    ]
  }

  # needs to be in place before install cassandra is run.  At the end of the install,
  # the installer will append cassandra.in.sh to the end of the included cassandra.in.sh

  provisioner "file" {
    source = "cassandra.in.sh"
    destination = "/tmp/cassandra.in.sh"
  }

  # Sourced by cassandra.in.sh on every Cassandra start to pick the AxonOps agent.
  provisioner "file" {
    source = "lib/edl-cassandra-agents.sh"
    destination = "/tmp/edl-cassandra-agents.sh"
  }

  provisioner "shell" {
    environment_vars = [
      # we need this to be set because install_cassandra checks for it and exits if it's not there
      # this is so we can source the file and test the functions outside of packer
      "INSTALL_CASSANDRA=1",
    ]
    script = "install/install_cassandra.sh"
  }

  # install Pyroscope Java agent for continuous profiling
  provisioner "shell" {
    script = "install/install_pyroscope_agent.sh"
  }

  # install axonops, including /etc/sudoers.d/axonops (validated with visudo)
  provisioner "shell" {
    script = "install/install_axon.sh"
  }

  provisioner "file" {
    source = "services"
    destination = "services"
  }

  provisioner "shell" {
    inline = [
       "sudo mv services/* /etc/systemd/system/"
    ]
  }

  provisioner "shell" {
    inline = [
      "mkdir -p /home/ubuntu/.config/htop/"
    ]
  }

  provisioner "file" {
    source = "htoprc"
    destination = "/home/ubuntu/.config/htop/htoprc"
  }

  # Save the warm apt archive cache back to S3 for the next build
  provisioner "shell" {
    inline = [
      ". /usr/local/lib/edl-cache.sh && apt_cache_save",
    ]
  }

  # This bake upgraded and installed packages again after the base image was verified. Fail it if
  # that left an apt timer, unattended-upgrades, needrestart or snap refresh able to upgrade or
  # restart packages on a running host. The script comes from the base image (see base.pkr.hcl).
  provisioner "shell" {
    inline = [
      "test -x /usr/local/sbin/edl-verify-no-auto-upgrades || { echo 'ERROR: the base AMI has no edl-verify-no-auto-upgrades: rebake the base image first'; exit 1; }",
      "/usr/local/sbin/edl-verify-no-auto-upgrades",
    ]
  }

  # Final image cleanup: prune build cruft so it is not baked into the AMI and to shrink
  # the EBS snapshot. This MUST run AFTER apt_cache_save above, otherwise the warm apt
  # archive cache would be stripped before it is persisted to S3, slowing future builds.
  # First we log a pre-prune inventory, then prune system caches/logs and the surgical set
  # of home-dir build leftovers. Runtime paths (.local/cqlsh, .config/htoprc, .ssh, shell
  # dotfiles) are deliberately left untouched.
  provisioner "shell" {
    inline = [
      "echo '=== image cleanup: pre-prune inventory ==='",
      "ls -la /home/ubuntu || true",
      "sudo du -sh /var/cache/apt/archives /var/lib/apt/lists /tmp /var/tmp /var/log /home/ubuntu/.cache 2>/dev/null || true",
      "df -h / || true",
      "echo '=== image cleanup: pruning ==='",
      # System caches and logs
      "sudo apt-get clean",
      "sudo rm -rf /var/cache/apt/archives/*.deb /var/lib/apt/lists/*",
      "sudo rm -rf /tmp/* /var/tmp/*",
      "sudo find /var/log -type f -exec truncate -s 0 {} +",
      # Home-dir build leftovers (surgical; tolerate absence)
      "rm -rf /home/ubuntu/cassandra /home/ubuntu/bin-cassandra /home/ubuntu/services /home/ubuntu/aliases.sh",
      "rm -rf /home/ubuntu/.cache /home/ubuntu/.wget-hsts /home/ubuntu/.bash_history /home/ubuntu/.m2 /home/ubuntu/.sudo_as_admin_successful /home/ubuntu/.lesshst",
      # Discard the now-freed blocks so EBS excludes them from the snapshot (this is what
      # actually shrinks the snapshot and cuts AMI-creation time). -av prints bytes trimmed
      # per filesystem for verification. No `|| true`: a fstrim failure must surface.
      "sudo fstrim -av",
    ]
  }
}


