/*
 * Copyright 2012 the original author or authors.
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

package ratpack.path

import ratpack.test.internal.RatpackGroovyDslSpec

class PathParamsSpec extends RatpackGroovyDslSpec {

  def "can parse url params"() {
    when:
    handlers {
      get(":a/:b/:c?") {
        response.send new LinkedHashMap(pathTokens).toString()
      }
      get("foo") {
        render "foo"
      }
    }

    then:
    getText("1/2/3") == [a: 1, b: 2, c: 3].toString()
    getText("1/2") == [a: 1, b: 2].toString()
    getText("foo") == "foo"
  }

  def "path params can contain an ampersand"() {
    when:
    handlers {
      get(":a/:b?") {
        response.send new LinkedHashMap(pathTokens).toString()
      }
    }

    then:
    getText("salt&pepper") == [a: "salt&pepper"].toString()
    getText("salt&pepper/oil&vinegar?c=1&d=2") == [a: "salt&pepper", b: "oil&vinegar"].toString()
  }

}
