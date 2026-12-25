package com.rustyrazorblade.easydblab.profiling

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

/**
 * Tests for [AsprofArgValidator] — the CLI-side guard that rejects async-profiler arguments
 * easy-db-lab reserves for its own output plumbing, before any SSH round-trip.
 */
class AsprofArgValidatorTest {
    private val validator = AsprofArgValidator()

    @ParameterizedTest
    @ValueSource(strings = ["-f", "--file", "-o", "--output", "--loop", "-d", "--duration", "--timeout"])
    fun `rejects a reserved flag in bare CLI form`(flag: String) {
        assertThat(validator.validate(listOf("-e", "cpu", flag, "value"))).isEqualTo(flag)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "-f=/tmp/x.jfr",
            "--file=/tmp/x.jfr",
            "-o=collapsed",
            "--output=collapsed",
            "--loop=1h",
            "--timeout=30",
        ],
    )
    fun `rejects a reserved flag in equals form`(arg: String) {
        assertThat(validator.validate(listOf("-e", "cpu", arg))).isEqualTo(arg)
    }

    @ParameterizedTest
    @ValueSource(strings = ["file=/tmp/x.jfr", "loop=1h", "timeout=30", "flat=10", "traces=5"])
    fun `rejects a reserved option in agent form`(arg: String) {
        assertThat(validator.validate(listOf(arg))).isEqualTo(arg)
    }

    @ParameterizedTest
    @ValueSource(strings = ["cpu,file=/tmp/elsewhere.jfr", "10ms,loop=1h", "cpu,timeout=30", "cpu,collapsed"])
    fun `rejects a reserved option smuggled after a comma`(value: String) {
        assertThat(validator.validate(listOf("-e", value))).isEqualTo(value)
    }

    @ParameterizedTest
    @ValueSource(strings = ["--nobatch", "nobatch"])
    fun `rejects the wall-clock batching switch in both spellings`(arg: String) {
        assertThat(validator.validate(listOf(arg))).isEqualTo(arg)
    }

    @Test
    fun `rejects the wall-clock batching switch appended to another flag`() {
        assertThat(validator.validate(listOf("-e", "wall", "--nobatch"))).isEqualTo("--nobatch")
    }

    @ParameterizedTest
    @ValueSource(strings = ["wall,nobatch", "nobatch,interval=10ms"])
    fun `rejects the wall-clock batching switch smuggled after a comma`(value: String) {
        assertThat(validator.validate(listOf("-e", value))).isEqualTo(value)
    }

    @Test
    fun `the batching switch is refused for corrupting the profile, not as output plumbing`() {
        // asprof 4.3 rejected --nobatch itself; 4.5 accepts it. The rejection has to explain the
        // corruption, because pointing someone at --loop describes neither the problem nor the fix.
        val message = validator.rejectionMessage("--nobatch")

        assertThat(message).contains("--nobatch")
        assertThat(message).contains("jdk.ExecutionSample")
        assertThat(message)
            .describedAs("--loop is irrelevant to an event-type change")
            .doesNotContain("--loop")
    }

    @Test
    fun `a comma-smuggled batching switch gets the corruption message, not the plumbing one`() {
        val message = validator.rejectionMessage("wall,nobatch")

        assertThat(message).contains("jdk.ExecutionSample")
        assertThat(message).doesNotContain("reserved by easy-db-lab")
    }

    @Test
    fun `rejects a bare output-format token in flag position`() {
        assertThat(validator.validate(listOf("collapsed"))).isEqualTo("collapsed")
        assertThat(validator.validate(listOf("-e", "cpu", "flamegraph"))).isEqualTo("flamegraph")
    }

    @Test
    fun `accepts an output-format word used as a flag value`() {
        assertThat(validator.validate(listOf("--include", "collapsed"))).isNull()
    }

    @Test
    fun `rejects an argument containing a newline`() {
        val arg = "cpu\nwall"
        assertThat(validator.validate(listOf("-e", arg))).isEqualTo(arg)
    }

    @Test
    fun `rejects an argument containing a NUL`() {
        val arg = "cpu\u0000wall"
        assertThat(validator.validate(listOf("-e", arg))).isEqualTo(arg)
    }

    @Test
    fun `accepts an argument containing spaces`() {
        assertThat(validator.validate(listOf("--include", "org.apache.cassandra spaced"))).isNull()
    }

    @Test
    fun `accepts profiling arguments that touch neither output nor rotation nor duration`() {
        val permitted =
            listOf(
                listOf("-e", "wall"),
                listOf("-i", "10ms"),
                listOf("--alloc", "2m"),
                listOf("--lock", "10ms"),
                // `vm`, not `dwarf`: async-profiler 4.4 made `dwarf` an alias for `vm` on HotSpot,
                // so listing it here would read as an endorsement of a flag whose meaning moved.
                listOf("--cstack", "vm"),
                listOf("--jfrsync", "profile"),
                listOf("--chunksize", "8m"),
                listOf("--include", "collapsed"),
            )
        permitted.forEach { args ->
            assertThat(validator.validate(args)).describedAs("args=%s", args).isNull()
        }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "-e cpu --wall 10ms",
            "--event cpu --wall 10ms",
            "-e itimer --wall 10ms",
            "-e ctimer --wall 10ms",
            "-e cpu-clock --wall 10ms",
            "-e cycles --wall 10ms",
            "-e java.util.HashMap.resize --wall 10ms",
            "-e=cpu --wall=10ms",
            "-e cpu,wall=10ms",
            "event=cpu,wall=10ms",
            "event=cycles wall=10ms",
            "cpu,wall",
        ],
    )
    fun `rejects an event that writes execution samples beside wall-clock sampling`(args: String) {
        val message = validator.rejection(args.split(" "))

        assertThat(message).contains("records wall-clock samples")
        assertThat(message).contains("CPU samples (jdk.ExecutionSample)")
        assertThat(message).contains("stop then start")
    }

    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        // The expected messages quote arguments with ' and say "JDK's", so ' cannot be the quote.
        quoteCharacter = '"',
        value = [
            "-e alloc --wall 10ms      | '-e alloc' records allocation samples",
            "-e lock --wall 10ms       | '-e lock' records lock samples",
            "-e nativemem --wall 10ms  | '-e nativemem' records native memory samples",
            "-e wall --alloc 2m        | '--alloc 2m' records allocation samples",
            "-e wall --lock 10ms       | '--lock 10ms' records lock samples",
            "-e wall --nativemem 1m    | '--nativemem 1m' records native memory samples",
            "-e wall --jfrsync profile | '--jfrsync profile' records the JDK's own JFR events",
            "--wall=10ms --alloc=2m    | '--alloc=2m' records allocation samples",
            "-e wall,alloc=2m          | 'alloc=2m' records allocation samples",
            "event=wall,lock=10ms      | 'lock=10ms' records lock samples",
            "-e wall,nativemem=1m      | 'nativemem=1m' records native memory samples",
            "-e wall,jfrsync=profile   | 'jfrsync=profile' records the JDK's own JFR events",
            "--wall 10ms --alloc 2m    | '--alloc 2m' records allocation samples",
            "-e wall --lock 10ms --alloc 2m | '--lock 10ms' records lock samples",
            // asprof writes a flag value as `,flag=value`, so what follows its comma is an option.
            "--wall 10ms --filter 1,cpu | 'cpu' records CPU samples",
            // async-profiler refuses a second event itself; the CLI refuses it first.
            "-e wall -e cpu | '-e cpu' records CPU samples",
            // The node appends `-o jfr ...`, so a trailing flag takes `-o` as its value and still records.
            "-e cpu --wall   | '--wall' records wall-clock samples, and '-e cpu' records CPU samples",
            "-e wall --alloc | '--alloc' records allocation samples",
            // A bare token after a flag's value is in option position; asprof would refuse it, and so does this.
            "-e cpu wall=10ms | 'wall=10ms' records wall-clock samples, and '-e cpu' records CPU samples",
        ],
    )
    fun `rejects any other sample beside wall-clock sampling, whose count the parser would overwrite`(
        args: String,
        expected: String,
    ) {
        // jfr-parser's values[0] is the count of the allocation, lock and malloc events as well as
        // the CPU weight, so a wall sample corrupts every one of them, not only the CPU profile.
        assertThat(validator.rejection(args.trim().split(" "))).contains(expected.trim())
    }

    @ParameterizedTest
    @ValueSource(strings = ["--all", "all", "-e cpu,all", "--wall 10ms --all"])
    fun `rejects the all shorthand, which records wall-clock samples beside the rest by itself`(args: String) {
        assertThat(validator.rejection(args.split(" ")))
            .contains("records wall-clock samples together with CPU, allocation and lock samples")
    }

    @Test
    fun `the combination message names both arguments`() {
        val message = validator.rejection(listOf("-e", "cpu", "-i", "10ms", "--wall", "10ms"))

        assertThat(message).contains("'--wall 10ms' records wall-clock samples, and '-e cpu' records CPU samples")
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "-e wall",
            "-e wall -i 10ms",
            "event=wall,interval=10ms",
            // With anything else recorded, async-profiler 4.5 does not default the event to cpu, so
            // a bare --wall is a wall-only session.
            "--wall 10ms",
            "--wall 10ms -i 10ms",
            // nativelock and method traces write events jfr-parser does not read.
            "-e wall --nativelock 10ms",
            "-e wall --trace java.util.HashMap.resize",
            "-e cpu --alloc 512k --lock 10ms",
            "-e cpu --jfrsync profile",
            "--include wall",
            "-e nativelock --wall 10ms",
            "-e wall --wall 10ms",
            // Up to its first comma, a token after a flag is that flag's value, not an option.
            "--wall 10ms --filter cpu,1",
            "--wall 10ms -i wall=10ms",
            // A trailing -e takes the node's appended -o as its event name, which async-profiler refuses.
            "--wall 10ms -e",
            // These CLI flags change how samples are taken or write events jfr-parser does not read;
            // none of them starts a recording jfr-parser weights.
            "--wall 10ms --proc 10s",
            "-e wall --record-cpu",
            "-e wall --ttsp",
            // After a no-value flag, a bare token is not scanned; asprof refuses it ("Unrecognized option").
            "-e wall --threads cpu",
            // asprof takes the next token as a flag's value whatever it is, so --alloc is the wall
            // interval here and no allocation recording starts.
            "--wall --alloc 2m",
        ],
    )
    fun `accepts a session where wall-clock sampling is alone or absent`(args: String) {
        assertThat(validator.rejection(args.split(" "))).isNull()
    }

    @Test
    fun `a reserved argument is reported before the wall-clock combination`() {
        assertThat(validator.rejection(listOf("-e", "cpu", "--wall", "10ms", "-f", "/tmp/x.jfr")))
            .contains("'-f' is reserved by easy-db-lab")
    }

    @Test
    fun `forwards an option it has never heard of`() {
        assertThat(validator.validate(listOf("--some-future-option", "17"))).isNull()
    }

    @Test
    fun `rejection message names the argument and points at the loop option`() {
        val message = validator.rejectionMessage("-f")
        assertThat(message).contains("-f")
        assertThat(message).contains("--loop")
    }

    @Test
    fun `a control character is refused for its own reason, not as a reserved flag`() {
        // A newline is rejected because the node reads arguments NUL-delimited and expands them as
        // argv without re-parsing — nothing to do with output plumbing. Telling someone their
        // newline "is reserved by easy-db-lab" and pointing them at --loop described neither the
        // problem nor anything they could act on.
        val message = validator.rejectionMessage("-e cpu\nwall")

        assertThat(message).contains("newline")
        assertThat(message).doesNotContain("reserved by easy-db-lab")
        assertThat(message)
            .describedAs("--loop cannot help with a control character")
            .doesNotContain("--loop")
    }
}
