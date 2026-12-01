/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *    http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package ratpack.exec.util.internal

import io.netty.channel.EventLoop
import ratpack.exec.Promise
import ratpack.test.exec.ExecHarness
import ratpack.test.internal.BaseRatpackSpec
import spock.lang.AutoCleanup

import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class DefaultReadWriteAccessSpec extends BaseRatpackSpec {

  @AutoCleanup
  ExecHarness harness = ExecHarness.harness(3)

  def "grants accesses that queue up behind a write during a drain"() {
    given:
    def queue = new EmptyPollHookQueue()
    def hookQueue = new AtomicReference<Queue>(queue)
    def access = new DefaultReadWriteAccess(Duration.ZERO) {
      @Override
      Queue newQueue() {
        def hooked = hookQueue.getAndSet(null)
        hooked != null ? hooked : new ConcurrentLinkedQueue<>()
      }
    }
    def firstRead = new CountDownLatch(1)
    def write = new CountDownLatch(1)
    def queuedRead = new CountDownLatch(1)

    queue.afterEmptyPoll = {
      queue.added.drainPermits()
      enqueueAndWaitUntilQueued(queue, access.write(Promise.value("w")), write)
      enqueueAndWaitUntilQueued(queue, access.read(Promise.value("r")), queuedRead)
    }

    when:
    harness.controller.fork().start { access.read(Promise.value("first")).then { firstRead.countDown() } }

    then:
    firstRead.await(10, TimeUnit.SECONDS)
    write.await(10, TimeUnit.SECONDS)
    queuedRead.await(10, TimeUnit.SECONDS)
  }

  // The caller blocks the draining event loop, so fork onto another one.
  private void enqueueAndWaitUntilQueued(EmptyPollHookQueue queue, Promise<String> promise, CountDownLatch granted) {
    def other = harness.controller.eventLoopGroup.find { !it.inEventLoop() } as EventLoop
    harness.controller.fork().eventLoop(other).start { promise.then { granted.countDown() } }
    assert queue.added.tryAcquire(10, TimeUnit.SECONDS)
  }

  /** Calls afterEmptyPoll once, on the polling thread, the first time poll() finds the queue empty. */
  static class EmptyPollHookQueue extends ConcurrentLinkedQueue<Object> {

    final Semaphore added = new Semaphore(0)
    volatile Runnable afterEmptyPoll

    @Override
    boolean add(Object o) {
      def result = super.add(o)
      added.release()
      result
    }

    @Override
    Object poll() {
      def polled = super.poll()
      if (polled == null) {
        def hook = afterEmptyPoll
        if (hook != null) {
          afterEmptyPoll = null
          hook.run()
        }
      }
      polled
    }
  }
}
