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

package top.continew.starter.data.autoconfigure;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import top.continew.starter.core.constant.PropertiesConstants;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 数据权限启用条件：显式配置 {@code mybatis-flex.extension.data-permission.enabled} 为
 * {@code true}（忽略大小写）时匹配，显式配置为其他值（如 {@code false}）时不匹配，缺省时
 * 按 {@code matchIfMissing = true} 匹配。
 *
 * <p>本条件仅判定配置开关，不校验 {@code DataPermissionFilter} Bean 是否存在；数据权限切面与
 * 方言的自动装配由 {@code DataPermissionRegistrar} 按过滤器 Bean 存在性统一判定。</p>
 *
 * @author hellokaton
 * @since 2.0.2
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Documented
@ConditionalOnProperty(prefix = PropertiesConstants.MYBATIS_FLEX_EXTENSION_DATA_PERMISSION,
    name = PropertiesConstants.ENABLED, havingValue = "true", matchIfMissing = true)
public @interface ConditionalOnEnabledDataPermission {
}
