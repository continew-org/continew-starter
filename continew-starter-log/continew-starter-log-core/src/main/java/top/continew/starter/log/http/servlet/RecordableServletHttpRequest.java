/*
 * Copyright (c) 2022-present Charles7c Authors. All Rights Reserved.
 * <p>
 * Licensed under the GNU LESSER GENERAL PUBLIC LICENSE 3.0;
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.gnu.org/licenses/lgpl.html
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package top.continew.starter.log.http.servlet;

import cn.hutool.core.text.CharSequenceUtil;
import cn.hutool.json.JSONUtil;
import org.springframework.http.HttpHeaders;
import org.springframework.web.util.UriUtils;
import org.springframework.web.util.WebUtils;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.core.util.ServletUtils;
import top.continew.starter.core.wrapper.RepeatReadRequestWrapper;
import top.continew.starter.log.http.RecordableHttpRequest;

import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * 可记录的 HTTP 请求信息适配器
 *
 * @author Andy Wilkinson（Spring Boot Actuator）
 * @author Charles7c
 * @author echo
 * @since 1.1.0
 */
public final class RecordableServletHttpRequest implements RecordableHttpRequest.WithUserAgent {

    private final HttpServletRequest request;

    /**
     * 使用 Servlet 请求创建可记录的请求适配器
     *
     * @param request Servlet 请求
     */
    public RecordableServletHttpRequest(HttpServletRequest request) {
        this.request = request;
    }

    @Override
    public String getMethod() {
        return request.getMethod();
    }

    @Override
    public URI getUrl() {
        String queryString = request.getQueryString();
        if (CharSequenceUtil.isBlank(queryString)) {
            return URI.create(request.getRequestURL().toString());
        }
        try {
            StringBuilder urlBuilder = this.appendQueryString(queryString);
            return new URI(urlBuilder.toString());
        } catch (URISyntaxException e) {
            String encoded = UriUtils.encodeQuery(queryString, StandardCharsets.UTF_8);
            StringBuilder urlBuilder = this.appendQueryString(encoded);
            return URI.create(urlBuilder.toString());
        }
    }

    @Override
    public String getPath() {
        return request.getRequestURI();
    }

    @Override
    public Map<String, String> getHeaders() {
        return ServletUtils.getHeaderMap(request);
    }

    /**
     * 从 Servlet 请求单独读取 {@code User-Agent}
     *
     * @return User-Agent 请求头值，不存在时为 {@code null}
     * @since 3.1.0
     */
    @Override
    public String readUserAgent() {
        return request.getHeader(HttpHeaders.USER_AGENT);
    }

    @Override
    public String getBody() {
        try {
            RepeatReadRequestWrapper wrappedRequest = WebUtils
                .getNativeRequest(request, RepeatReadRequestWrapper.class);
            if (wrappedRequest == null || ServletUtils.isMultipart(request)) {
                return null;
            }
            String body = wrappedRequest.getContentAsString();
            return JSONUtil.isTypeJSON(body) ? body : null;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public String getParams() {
        String body = this.getBody();
        return CharSequenceUtil.isNotBlank(body) ? body
            : JSONUtil.toJsonStr(ServletUtils.getParamMap(request));
    }

    @Override
    public String getIp() {
        return ServletUtils.getClientIP(request);
    }

    /**
     * URL 追加查询字符串
     *
     * @param queryString 查询字符串
     * @return StringBuilder
     */
    private StringBuilder appendQueryString(String queryString) {
        return new StringBuilder().append(request.getRequestURL())
            .append(StringConstants.QUESTION_MARK)
            .append(queryString);
    }
}
