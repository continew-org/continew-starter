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

package top.continew.starter.extension.crud.service;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import top.continew.starter.extension.crud.model.query.SortQuery;

import jakarta.servlet.http.HttpServletResponse;

/**
 * CRUD 业务接口导出重载测试。
 *
 * <p>
 * 四参导出是接口默认方法，未重写它的实现（含使用方自定义实现）必须落到三参导出上，否则升级后既有导出实现不再被调用。
 * </p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@SuppressWarnings("unchecked")
class CrudServiceExportTest {

    /**
     * 仅重写三参导出时，四参默认实现应委托给它。
     */
    @Test
    void shouldDefaultExportDelegateToThreeArgExport() {
        CrudService<String, String, String, String> service =
            mock(CrudService.class, CALLS_REAL_METHODS);
        HttpServletResponse response = mock(HttpServletResponse.class);
        SortQuery sortQuery = new SortQuery();

        service.export("query", sortQuery, "用户数据", response);

        verify(service).export(eq("query"), same(sortQuery), same(response));
    }
}
