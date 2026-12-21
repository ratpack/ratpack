/*
 * Copyright 2013 the original author or authors.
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

package ratpack.core.server

import ratpack.core.service.Service
import ratpack.core.service.StopEvent
import ratpack.exec.Blocking
import ratpack.test.internal.RatpackGroovyDslSpec
import spock.util.concurrent.PollingConditions

import java.nio.channels.ClosedChannelException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ShutdownSpec extends RatpackGroovyDslSpec {

  private PollingConditions conditions = new PollingConditions()

  def "can invoke shutdown"() {
    when:
    handlers {
      get {
        get(Stopper).stop()
        response.send("ok")
      }
    }

    then:
    def serverAddress = address.toString()
    getText(serverAddress) == "ok"

    and:

    conditions.eventually { !server.running }

    when:
    get(serverAddress)

    then:
    def e = thrown RuntimeException
    e.cause instanceof ConnectException || e.cause instanceof ClosedChannelException
  }

  def "kept-alive connection does not reach the handler once stop begins"() {
    given:
    def handlerCalls = new AtomicInteger()
    def stopStarted = new CountDownLatch(1)
    def releaseStop = new CountDownLatch(1)
    bindings {
      bindInstance new BlockingStopService(stopStarted, releaseStop)
    }
    handlers {
      get {
        handlerCalls.incrementAndGet()
        response.send("ok")
      }
    }

    when: "a first request is served on a kept-alive connection"
    def socket = new Socket(address.host, address.port)
    socket.soTimeout = 10000
    def out = socket.outputStream
    def input = socket.inputStream
    out.write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".bytes)
    out.flush()
    def firstResponse = readResponse(input)

    then:
    firstResponse.contains("200")
    firstResponse.endsWith("ok")
    handlerCalls.get() == 1

    when: "the server starts stopping and services are stopping"
    def stopThread = Thread.start { server.stop() }
    stopStarted.await(10, TimeUnit.SECONDS)

    and: "a second request is sent on the same connection"
    def secondResponse = ""
    try {
      out.write("GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".bytes)
      out.flush()
      secondResponse = readUntilClose(input)
    } catch (SocketException ignored) {
      // The idle connection was closed as stop began.
    } finally {
      releaseStop.countDown()
      stopThread.join(10000)
      socket.close()
    }

    then: "it is not dispatched to the handler"
    handlerCalls.get() == 1
    !secondResponse.contains("ok")
  }

  private static String readResponse(InputStream input) {
    def header = new StringBuilder()
    def window = ""
    while (!window.endsWith("\r\n\r\n")) {
      int b = input.read()
      assert b != -1: "connection closed while reading response headers: $header"
      header.append((char) b)
      window = (window + (char) b).takeRight(4)
    }
    def matcher = header.toString() =~ /(?i)content-length:\s*(\d+)/
    assert matcher.find(): "no content-length in response: $header"
    int length = matcher.group(1).toInteger()
    def body = new byte[length]
    int read = 0
    while (read < length) {
      int n = input.read(body, read, length - read)
      assert n != -1: "connection closed while reading response body"
      read += n
    }
    header.toString() + new String(body, "UTF-8")
  }

  private static String readUntilClose(InputStream input) {
    def result = new StringBuilder()
    try {
      int b
      while ((b = input.read()) != -1) {
        result.append((char) b)
      }
    } catch (SocketTimeoutException ignored) {
      // No response within the timeout also proves nothing was dispatched.
    }
    result.toString()
  }

  static class BlockingStopService implements Service {

    private final CountDownLatch stopStarted
    private final CountDownLatch releaseStop

    BlockingStopService(CountDownLatch stopStarted, CountDownLatch releaseStop) {
      this.stopStarted = stopStarted
      this.releaseStop = releaseStop
    }

    @Override
    void onStop(StopEvent event) throws Exception {
      stopStarted.countDown()
      Blocking.op {
        releaseStop.await(10, TimeUnit.SECONDS)
      }.then()
    }
  }
}
