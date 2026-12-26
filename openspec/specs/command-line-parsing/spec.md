# Command Line Parsing

## Purpose

The CLI and the REPL SHALL treat a parsed command line the same way before any command runs: help or version asked of any level of the line is printed, and an option that the command which runs would never see is refused.  picocli runs only the deepest command of a line, and no subcommand reads its parent's options, so without these rules such an option is dropped with no error.

## Requirements

### Requirement: Print help asked of any level of a line

When a line asks for help or version at any level, the root included, the CLI and the REPL SHALL print the help or version of the first level that asked, exit 0, and run no command.

#### Scenario: Help before a packaged kit name

- **WHEN** the user runs `easy-db-lab kit install --help clickhouse`
- **THEN** the help of `kit install` SHALL be printed
- **AND** the process SHALL exit with code 0, and nothing SHALL be installed

#### Scenario: Help before a subcommand of the root or a group

- **WHEN** the user runs `easy-db-lab --help up` or `easy-db-lab kit --help install`
- **THEN** the help of `easy-db-lab` or of `kit` SHALL be printed, and `up` or `kit install` SHALL NOT run

#### Scenario: Help on a lifecycle command in the REPL

- **WHEN** the user types `kit uninstall --help` in the REPL
- **THEN** the help of `kit uninstall` SHALL be printed, and nothing SHALL be uninstalled

### Requirement: Refuse a group option before its subcommand

When a line gives a command group an option (other than help or version) and then names one of the group's subcommands, the CLI and the REPL SHALL fail the line as a usage error (exit code 2) before the command lifecycle, its proxy preflight or any write.  The message SHALL name the subcommand, each such option and the group, with no exception class, and the usage of the group SHALL follow it.

#### Scenario: An ad-hoc install option before a packaged kit name

- **WHEN** the user runs `easy-db-lab kit install --kit x clickhouse`
- **THEN** the CLI SHALL print `'easy-db-lab kit install clickhouse' does not use --kit: that option is given to 'easy-db-lab kit install'. Give each option after the command it belongs to.`, then the usage of `kit install`
- **AND** the process SHALL exit with code 2, and no event SHALL be emitted and nothing written

#### Scenario: The REPL line after a refused line

- **WHEN** a REPL line is refused for a group option and the next line names the same subcommand with no group option
- **THEN** the next line SHALL run
