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

package top.continew.starter.extension.crud.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RestController;
import top.continew.starter.extension.crud.annotation.CrudApi;
import top.continew.starter.extension.crud.annotation.CrudRequestMapping;
import top.continew.starter.extension.crud.model.query.SortQuery;
import top.continew.starter.extension.crud.service.CrudService;
import top.continew.starter.extension.crud.test.CrudTestApplication;

import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;

/**
 * 导出端点文件名称参数绑定测试
 * <p>
 * 请求经真实 {@link AbstractCrudController} 子类端点进入，覆盖两件事：fileName 未使用
 * {@code @RequestParam} 显式声明，查询参数绑定依赖编译期 {@code -parameters} 保留的参数名；
 * 以及文件名称缺省时改由三参导出承接（既有重写点保持生效）。
 *
 * @author luoqiz
 * @since 3.1.0
 */
@SpringBootTest(classes = CrudTestApplication.class)
@AutoConfigureMockMvc
@Import(ExportFileNameBindingTest.ExportBindingController.class)
class ExportFileNameBindingTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CrudService<String, String, ExportQuery, ExportReq> baseService;

    @Test
    void shouldBindFileNameIntoExportEndpoint() throws Exception {
        this.mockMvc.perform(get("/test-export-binding/export").param("fileName", "用户数据"))
            .andExpect(status().isOk());

        verify(this.baseService).export(any(ExportQuery.class), any(SortQuery.class),
            eq("用户数据"), any(HttpServletResponse.class));
    }

    @Test
    void shouldInvokeThreeArgExportWhenFileNameAbsent() throws Exception {
        this.mockMvc.perform(get("/test-export-binding/export")).andExpect(status().isOk());

        verify(this.baseService).export(any(ExportQuery.class), any(SortQuery.class),
            any(HttpServletResponse.class));
    }

    @Test
    void shouldInvokeThreeArgExportWhenFileNameBlank() throws Exception {
        this.mockMvc.perform(get("/test-export-binding/export").param("fileName", "  "))
            .andExpect(status().isOk());

        verify(this.baseService).export(any(ExportQuery.class), any(SortQuery.class),
            any(HttpServletResponse.class));
    }

    /**
     * 与真实业务控制器形态一致的导出端点
     */
    @RestController
    @CrudRequestMapping("/test-export-binding")
    static class ExportBindingController extends
        AbstractCrudController<CrudService<String, String, ExportQuery, ExportReq>, String, String, ExportQuery, ExportReq> {

        @Override
        public void preHandle(CrudApi crudApi, Object[] args, Method targetMethod,
            Class<?> targetClass) {
            // 端点绑定由 MVC 完成，此处无需前置处理
        }
    }

    static class ExportQuery {
    }

    static class ExportReq {
    }
}
