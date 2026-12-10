package com.rustyrazorblade.easydblab.di

import com.rustyrazorblade.easydblab.output.ConsolePrompter
import com.rustyrazorblade.easydblab.output.Prompter
import com.rustyrazorblade.easydblab.output.SetupPrompts
import org.koin.dsl.module

/**
 * Koin module for user prompting: the [ConsolePrompter], and the [SetupPrompts] that every
 * destination's profile setup builds on. Tests replace the [Prompter] with a scripted one.
 */
val prompterModule =
    module {
        single<Prompter> { ConsolePrompter() }
        single { SetupPrompts(get(), get()) }
    }
