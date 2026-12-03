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

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import top.continew.starter.extension.crud.test.CrudTestApplication;

/**
 * 导出接口文件名称参数绑定测试
 * <p>
 * 回归验证：export 的 fileName 未使用 @RequestParam 显式声明，依赖编译期 -parameters 保留的参数名完成查询参数绑定。 若参数名丢失，Spring
 * 无法将请求参数绑定到 fileName，此测试会失败。
 *
 * @author luoqiz
 * @since 3.1.0
 */
@SpringBootTest(classes = CrudTestApplication.class)
@AutoConfigureMockMvc
@Import(ExportFileNameBindingTest.ExportEchoController.class)
class ExportFileNameBindingTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void shouldBindNullWhenFileNameAbsent() throws Exception {
        this.mockMvc.perform(get("/test-export-echo/export"))
            .andExpect(status().isOk())
            .andExpect(content().string("null"));
    }

    @Test
    void shouldBindFileNameWhenProvided() throws Exception {
        this.mockMvc.perform(get("/test-export-echo/export").param("fileName", "用户数据"))
            .andExpect(status().isOk())
            .andExpect(content().string("用户数据"));
    }

    @Test
    void shouldKeepBlankWhenBlankProvided() throws Exception {
        // 空白串交由业务层 parseExportFileName 回退默认名称，绑定层应原样传递
        this.mockMvc.perform(get("/test-export-echo/export").param("fileName", "  "))
            .andExpect(status().isOk())
            .andExpect(content().string("  "));
    }

    /**
     * 与 AbstractCrudController#export 参数形态一致的回显控制器
     */
    @RestController
    static class ExportEchoController {

        @GetMapping("/test-export-echo/export")
        public String export(String fileName) {
            return String.valueOf(fileName);
        }
    }
}
