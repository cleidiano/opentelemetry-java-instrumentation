/*
 * Copyright The OpenTelemetry Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package io.opentelemetry.javaagent.instrumentation.kotlinxcoroutines.v1_0

import io.opentelemetry.instrumentation.annotations.WithSpan
import io.opentelemetry.instrumentation.testing.junit.AgentInstrumentationExtension
import io.opentelemetry.sdk.testing.assertj.TraceAssert
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.util.function.Consumer

// A flow requires the values to be emitted in the context it was collected in. The span's context
// element, which the agent adds to the callee of a tail delegated WithSpan, must not fail that
// check (#21159).
class TailCallWithSpanFlowTest {

  companion object {
    @JvmStatic
    @RegisterExtension
    val testing = AgentInstrumentationExtension.create()
  }

  private val tracer = testing.openTelemetry.getTracer("test")

  @Test
  fun `annotated tail call to emit inside a flow`() {
    assertThat(runBlocking { flow { annotatedEmit(this) }.toList() }).containsExactly(1)

    testing.waitAndAssertTraces(
      { trace -> trace.hasSpansSatisfyingExactly({ it.hasName("emit").hasNoParent() }) },
    )
  }

  @Test
  fun `annotated callee that suspends before emitting keeps its span`() {
    assertThat(runBlocking { flow { annotatedDelayThenEmit(this) }.toList() }).containsExactly(1)

    testing.waitAndAssertTraces(delayThenEmitTrace())
  }

  @Test
  fun `annotated callee that suspends before emitting keeps its span on another dispatcher`() {
    assertThat(runBlocking { withContext(Dispatchers.Default) { flow { annotatedDelayThenEmit(this) }.toList() } })
      .containsExactly(1)

    testing.waitAndAssertTraces(delayThenEmitTrace())
  }

  @Test
  fun `span started after the emit is a child of the annotated callee`() {
    assertThat(runBlocking { flow { annotatedEmitThenChild(this) }.toList() }).containsExactly(1)

    testing.waitAndAssertTraces(
      { trace ->
        trace.hasSpansSatisfyingExactly(
          { it.hasName("emit-child").hasNoParent() },
          { it.hasName("after-emit").hasParent(trace.getSpan(0)) },
        )
      },
    )
  }

  @Test
  fun `nested annotated tail calls to emit inside a flow`() {
    assertThat(runBlocking { flow { annotatedOuterEmit(this) }.toList() }).containsExactly(1)

    testing.waitAndAssertTraces(
      { trace ->
        trace.hasSpansSatisfyingExactly(
          { it.hasName("outer-emit").hasNoParent() },
          { it.hasName("inner-emit").hasParent(trace.getSpan(0)) },
        )
      },
    )
  }

  @Test
  fun `nested annotated callee that suspends before emitting keeps both spans`() {
    assertThat(runBlocking { flow { annotatedOuterDelayThenEmit(this) }.toList() }).containsExactly(1)

    testing.waitAndAssertTraces(
      { trace ->
        trace.hasSpansSatisfyingExactly(
          { it.hasName("outer-delay").hasNoParent() },
          { it.hasName("inner-delay").hasParent(trace.getSpan(0)) },
          { it.hasName("before").hasParent(trace.getSpan(1)) },
          { it.hasName("after").hasParent(trace.getSpan(1)) },
        )
      },
    )
  }

  private fun delayThenEmitTrace(): Consumer<TraceAssert> = Consumer<TraceAssert> { trace ->
    trace.hasSpansSatisfyingExactly(
      { it.hasName("delay-emit").hasNoParent() },
      { it.hasName("before").hasParent(trace.getSpan(0)) },
      { it.hasName("after").hasParent(trace.getSpan(0)) },
    )
  }

  @WithSpan("emit")
  private suspend fun annotatedEmit(collector: FlowCollector<Int>) = plainEmit(collector)

  private suspend fun plainEmit(collector: FlowCollector<Int>) = collector.emit(1)

  @WithSpan("delay-emit")
  private suspend fun annotatedDelayThenEmit(collector: FlowCollector<Int>) = delayThenEmit(collector)

  private suspend fun delayThenEmit(collector: FlowCollector<Int>) {
    tracedChild("before")
    delay(5)
    tracedChild("after")
    collector.emit(1)
  }

  @WithSpan("outer-emit")
  private suspend fun annotatedOuterEmit(collector: FlowCollector<Int>) = annotatedInnerEmit(collector)

  @WithSpan("inner-emit")
  private suspend fun annotatedInnerEmit(collector: FlowCollector<Int>) = plainEmit(collector)

  @WithSpan("outer-delay")
  private suspend fun annotatedOuterDelayThenEmit(collector: FlowCollector<Int>) = annotatedInnerDelayThenEmit(collector)

  @WithSpan("inner-delay")
  private suspend fun annotatedInnerDelayThenEmit(collector: FlowCollector<Int>) = delayThenEmit(collector)

  @WithSpan("emit-child")
  private suspend fun annotatedEmitThenChild(collector: FlowCollector<Int>) = emitThenChild(collector)

  private suspend fun emitThenChild(collector: FlowCollector<Int>) {
    collector.emit(1)
    tracedChild("after-emit")
  }

  private fun tracedChild(name: String) {
    tracer.spanBuilder(name).startSpan().end()
  }
}
