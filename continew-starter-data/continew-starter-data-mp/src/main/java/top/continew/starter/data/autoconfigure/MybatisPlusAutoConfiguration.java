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

import com.baomidou.mybatisplus.autoconfigure.MybatisPlusPropertiesCustomizer;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.BlockAttackInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.util.GeneralPropertySourceFactory;
import top.continew.starter.data.autoconfigure.idgenerator.MyBatisPlusIdGeneratorConfiguration;
import top.continew.starter.data.handler.CompositeBaseEnumTypeHandler;

import jakarta.annotation.PostConstruct;
import java.util.List;

/**
 * MyBatis Plus 自动配置
 *
 * @author Charles7c
 * @since 1.0.0
 */
@AutoConfiguration
@EnableTransactionManagement(proxyTargetClass = true)
@EnableConfigurationProperties(MyBatisPlusExtensionProperties.class)
@ConditionalOnProperty(prefix = PropertiesConstants.MYBATIS_PLUS_EXTENSION,
    name = PropertiesConstants.ENABLED, havingValue = "true")
@PropertySource(value = "classpath:default-data-mybatis-plus.yml",
    factory = GeneralPropertySourceFactory.class)
@Import({MyBatisPlusIdGeneratorConfiguration.class})
public class MybatisPlusAutoConfiguration {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(MybatisPlusAutoConfiguration.class);

    /**
     * MyBatis Plus 配置
     *
     * @since 2.4.0
     */
    @Bean
    public MybatisPlusPropertiesCustomizer mybatisPlusPropertiesCustomizer() {
        return properties -> properties.getConfiguration()
            .setDefaultEnumTypeHandler(CompositeBaseEnumTypeHandler.class);
    }

    /**
     * MyBatis Plus 插件配置
     *
     * @param properties 扩展配置属性
     * @param innerInterceptorProvider 外部拦截器提供者（按 {@code @Order} / {@code Ordered} 排序）
     * @return MyBatis Plus 拦截器
     */
    @Bean
    @ConditionalOnMissingBean
    public MybatisPlusInterceptor mybatisPlusInterceptor(
        MyBatisPlusExtensionProperties properties,
        ObjectProvider<InnerInterceptor> innerInterceptorProvider) {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // 外部拦截器按 @Order / Ordered 顺序注册，并位于内置插件之前
        List<InnerInterceptor> customInterceptors = innerInterceptorProvider.orderedStream()
            .toList();
        customInterceptors.forEach(interceptor::addInnerInterceptor);
        // 分页插件
        MyBatisPlusExtensionProperties.PaginationProperties paginationProperties =
            properties.getPagination();
        if (paginationProperties != null && paginationProperties.isEnabled()
            && !containsInterceptor(customInterceptors, PaginationInnerInterceptor.class)) {
            interceptor.addInnerInterceptor(this.paginationInnerInterceptor(paginationProperties));
        }
        // 乐观锁插件
        if (properties.isOptimisticLockerEnabled()
            && !containsInterceptor(customInterceptors, OptimisticLockerInnerInterceptor.class)) {
            interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        }
        // 防全表更新与删除插件
        if (properties.isBlockAttackPluginEnabled()
            && !containsInterceptor(customInterceptors, BlockAttackInnerInterceptor.class)) {
            interceptor.addInnerInterceptor(new BlockAttackInnerInterceptor());
        }
        return interceptor;
    }

    /**
     * 判断拦截器列表中是否已存在指定类型的拦截器
     *
     * @param interceptors 拦截器列表
     * @param targetType   目标拦截器类型
     * @return 是否已存在
     */
    private boolean containsInterceptor(List<InnerInterceptor> interceptors,
        Class<? extends InnerInterceptor> targetType) {
        return interceptors.stream().anyMatch(targetType::isInstance);
    }

    /**
     * 分页插件配置（<a href="https://baomidou.com/pages/97710a/#paginationinnerinterceptor">PaginationInnerInterceptor</a>）
     *
     * @param paginationProperties 分页配置属性
     * @return 分页插件
     */
    private PaginationInnerInterceptor paginationInnerInterceptor(
        MyBatisPlusExtensionProperties.PaginationProperties paginationProperties) {
        // 对于单一数据库类型来说，都建议配置该值，避免每次分页都去抓取数据库类型
        PaginationInnerInterceptor paginationInnerInterceptor =
            new PaginationInnerInterceptor(paginationProperties
                .getDbType());
        paginationInnerInterceptor.setOverflow(paginationProperties.isOverflow());
        paginationInnerInterceptor.setMaxLimit(paginationProperties.getMaxLimit());
        return paginationInnerInterceptor;
    }

    @PostConstruct
    public void postConstruct() {
        LOGGER.debug(
            "[ContiNew Starter] - Auto Configuration 'MyBatis Plus' completed initialization.");
    }
}
