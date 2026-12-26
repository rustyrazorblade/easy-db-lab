package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.commands.BuildBaseImage
import com.rustyrazorblade.easydblab.commands.BuildCassandraImage
import com.rustyrazorblade.easydblab.commands.BuildImage
import com.rustyrazorblade.easydblab.commands.Clean
import com.rustyrazorblade.easydblab.commands.ConfigureAWS
import com.rustyrazorblade.easydblab.commands.ConfigureAxonOps
import com.rustyrazorblade.easydblab.commands.Down
import com.rustyrazorblade.easydblab.commands.Help
import com.rustyrazorblade.easydblab.commands.Hosts
import com.rustyrazorblade.easydblab.commands.Init
import com.rustyrazorblade.easydblab.commands.Ip
import com.rustyrazorblade.easydblab.commands.PruneAMIs
import com.rustyrazorblade.easydblab.commands.Repl
import com.rustyrazorblade.easydblab.commands.Server
import com.rustyrazorblade.easydblab.commands.SetupInstance
import com.rustyrazorblade.easydblab.commands.ShowIamPolicies
import com.rustyrazorblade.easydblab.commands.Status
import com.rustyrazorblade.easydblab.commands.Up
import com.rustyrazorblade.easydblab.commands.UploadAuthorizedKeys
import com.rustyrazorblade.easydblab.commands.Version
import com.rustyrazorblade.easydblab.commands.aws.Vpcs
import com.rustyrazorblade.easydblab.commands.cassandra.DownloadConfig
import com.rustyrazorblade.easydblab.commands.cassandra.ListVersions
import com.rustyrazorblade.easydblab.commands.cassandra.Restart
import com.rustyrazorblade.easydblab.commands.cassandra.Start
import com.rustyrazorblade.easydblab.commands.cassandra.Stop
import com.rustyrazorblade.easydblab.commands.cassandra.UpdateConfig
import com.rustyrazorblade.easydblab.commands.cassandra.UseCassandra
import com.rustyrazorblade.easydblab.commands.cassandra.WriteConfig
import com.rustyrazorblade.easydblab.commands.cassandra.profiler.ProfilingFetch
import com.rustyrazorblade.easydblab.commands.cassandra.profiler.ProfilingFlamegraph
import com.rustyrazorblade.easydblab.commands.cassandra.profiler.ProfilingStart
import com.rustyrazorblade.easydblab.commands.cassandra.profiler.ProfilingStatus
import com.rustyrazorblade.easydblab.commands.cassandra.profiler.ProfilingStop
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressFields
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressInfo
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressList
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressLogs
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressStart
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressStatus
import com.rustyrazorblade.easydblab.commands.cassandra.stress.StressStop
import com.rustyrazorblade.easydblab.commands.exec.ExecList
import com.rustyrazorblade.easydblab.commands.exec.ExecRun
import com.rustyrazorblade.easydblab.commands.exec.ExecStop
import com.rustyrazorblade.easydblab.commands.grafana.GrafanaAnnotate
import com.rustyrazorblade.easydblab.commands.grafana.GrafanaBackup
import com.rustyrazorblade.easydblab.commands.grafana.GrafanaUpdateConfig
import com.rustyrazorblade.easydblab.commands.opensearch.OpenSearchStart
import com.rustyrazorblade.easydblab.commands.opensearch.OpenSearchStatus
import com.rustyrazorblade.easydblab.commands.opensearch.OpenSearchStop
import com.rustyrazorblade.easydblab.commands.profile.ProfileShow
import com.rustyrazorblade.easydblab.commands.profile.ProfileUse
import com.rustyrazorblade.easydblab.commands.profile.SetupProfile
import com.rustyrazorblade.easydblab.commands.profiling.ProfilingServices
import com.rustyrazorblade.easydblab.commands.socks.SocksStart
import com.rustyrazorblade.easydblab.commands.socks.SocksStop
import com.rustyrazorblade.easydblab.commands.spark.SparkJobs
import com.rustyrazorblade.easydblab.commands.spark.SparkLogs
import com.rustyrazorblade.easydblab.commands.spark.SparkStatus
import com.rustyrazorblade.easydblab.commands.spark.SparkSubmit
import com.rustyrazorblade.easydblab.commands.tracing.TracingGet
import com.rustyrazorblade.easydblab.commands.tracing.TracingSearch
import com.rustyrazorblade.easydblab.services.ProfileSetupCommandProvider
import org.koin.dsl.module

/**
 * Koin module for registering all PicoCLI commands.
 * Commands are registered as factories to provide fresh instances per request.
 */
val commandsModule =
    module {
        // Top-level commands
        factory { BuildBaseImage() }
        factory { BuildCassandraImage() }
        factory { BuildImage() }
        factory { Clean() }
        factory { ConfigureAWS() }
        factory { ConfigureAxonOps() }
        factory { ExecRun() }
        factory { ExecList() }
        factory { ExecStop() }
        factory { Help() }
        factory { Hosts() }
        factory { Init() }
        factory { Ip() }
        factory { PruneAMIs() }
        factory { Repl() }
        factory { Server() }
        factory { SetupInstance() }
        factory { ProfileShow() }
        factory { SetupProfile() }
        factory { ProfileUse() }
        factory { ShowIamPolicies() }
        factory { SocksStart() }
        factory { SocksStop() }
        factory { Status() }
        factory { Up() }
        factory { UploadAuthorizedKeys() }
        factory { Version() }

        // AWS subcommands
        factory { Vpcs() }

        // Cassandra subcommands
        factory { Down() }
        factory { DownloadConfig() }
        factory { ListVersions() }
        factory { Restart() }
        factory { Start() }
        factory { Stop() }
        factory { UpdateConfig() }
        factory { UseCassandra() }
        factory { WriteConfig() }

        // Profiling subcommands
        factory { ProfilingFetch() }
        factory { ProfilingFlamegraph() }
        factory { ProfilingStart() }
        factory { ProfilingStatus() }
        factory { ProfilingStop() }

        // Stress subcommands
        factory { StressFields() }
        factory { StressInfo() }
        factory { StressList() }
        factory { StressLogs() }
        factory { StressStart() }
        factory { StressStatus() }
        factory { StressStop() }

        // Grafana subcommands
        factory { GrafanaAnnotate() }
        factory { GrafanaBackup() }
        factory { GrafanaUpdateConfig() }

        // OpenSearch subcommands
        factory { OpenSearchStart() }
        factory { OpenSearchStatus() }
        factory { OpenSearchStop() }

        // Spark subcommands
        factory { SparkJobs() }
        factory { SparkLogs() }
        factory { SparkStatus() }
        factory { SparkSubmit() }

        // Tracing subcommands
        factory { TracingSearch() }
        factory { TracingGet() }

        // Profile read subcommands
        factory { ProfilingServices() }

        // Supplies the profile setup command to CommandExecutor, which must not name a command class
        single<ProfileSetupCommandProvider> { ProfileSetupCommandProvider { get<SetupProfile>() } }
    }
