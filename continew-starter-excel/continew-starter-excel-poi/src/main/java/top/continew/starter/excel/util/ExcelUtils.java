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

package top.continew.starter.excel.util;

import cn.hutool.json.JSONArray;
import cn.hutool.json.JSONObject;
import org.apache.poi.hssf.usermodel.HSSFDataValidation;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.ClientAnchor.AnchorType;
import org.apache.poi.ss.usermodel.DataValidation;
import org.apache.poi.ss.usermodel.DataValidationConstraint;
import org.apache.poi.ss.usermodel.DataValidationHelper;
import org.apache.poi.ss.usermodel.Drawing;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.CellRangeAddressList;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFClientAnchor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;
import top.continew.excel.annotation.ExcelExport;
import top.continew.excel.annotation.ExcelImport;
import top.continew.starter.excel.model.ExcelClassField;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Excel导入导出工具类
 *
 * @author jiang4yu
 * @since 2.13.0
 */
// Excel 导入导出基于注解反射为实体字段（含 private）赋值，setAccessible 为核心机制（S3011）；
// java.util.Date 为兼容既有实体字段类型与单元格数据的数据边界，无法整体迁移 java.time（S2143 已在 Sonar 分析配置中按文件排除）
@SuppressWarnings({"unused", "java:S3011"})
public class ExcelUtils {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExcelUtils.class);

    /**
     * 禁止实例化（工具类）
     */
    private ExcelUtils() {
    }

    public static final String ROW_MERGE = "row_merge";
    public static final String COLUMN_MERGE = "column_merge";
    private static final String XLSX = ".xlsx";
    private static final String XLS = ".xls";
    private static final String DATE_FORMAT = "yyyy-MM-dd HH:mm:ss";
    private static final String ROW_NUM = "rowNum";
    private static final String ROW_DATA = "rowData";
    private static final String ROW_TIPS = "rowTips";
    private static final int CELL_OTHER = 0;
    private static final int CELL_ROW_MERGE = 1;
    private static final int CELL_COLUMN_MERGE = 2;
    private static final int IMG_HEIGHT = 30;
    private static final int IMG_WIDTH = 30;
    private static final char LEAN_LINE = '/';
    private static final int BYTES_DEFAULT_LENGTH = 10240;
    private static final NumberFormat NUMBER_FORMAT = NumberFormat.getNumberInstance();

    /**
     * 读取 Excel 文件第一个 sheet 的数据
     *
     * @param file Excel 文件
     * @return 以表头为键的行数据数组
     * @throws IOException 读取文件失败
     */
    public static JSONArray readFile(File file) throws IOException {
        return readExcel(null, file);
    }

    /**
     * 读取 Excel 文件第一个 sheet 并转换为指定类型对象列表
     *
     * @param file                         Excel 文件
     * @param clazz                        目标对象类型
     * @param <T>                          目标对象类型
     * @return 对象列表
     * @throws IOException                  读取文件失败
     * @throws ReflectiveOperationException 实例化或设置属性失败
     */
    public static <T> List<T> readFile(File file, Class<T> clazz)
        throws IOException, ReflectiveOperationException {
        JSONArray array = readFile(file);
        return getBeanList(array, clazz);
    }

    /**
     * 读取上传的 Excel 文件第一个 sheet 的数据
     *
     * @param mFile 上传文件
     * @return 以表头为键的行数据数组
     * @throws IOException 读取文件失败
     */
    public static JSONArray readMultipartFile(MultipartFile mFile) throws IOException {
        return readExcel(mFile, null);
    }

    /**
     * 读取上传的 Excel 文件第一个 sheet 并转换为指定类型对象列表
     *
     * @param mFile                        上传文件
     * @param clazz                        目标对象类型
     * @param <T>                          目标对象类型
     * @return 对象列表
     * @throws IOException                  读取文件失败
     * @throws ReflectiveOperationException 实例化或设置属性失败
     */
    public static <T> List<T> readMultipartFile(MultipartFile mFile, Class<T> clazz)
        throws IOException, ReflectiveOperationException {
        JSONArray array = readMultipartFile(mFile);
        return getBeanList(array, clazz);
    }

    /**
     * 读取 Excel 文件全部 sheet 的数据
     *
     * @param file Excel 文件
     * @return sheet 名称与行数据数组的映射
     * @throws IOException 读取文件失败
     */
    public static Map<String, JSONArray> readFileManySheet(File file) throws IOException {
        return readExcelManySheet(null, file);
    }

    /**
     * 读取上传的 Excel 文件全部 sheet 的数据
     *
     * @param file 上传文件
     * @return sheet 名称与行数据数组的映射
     * @throws IOException 读取文件失败
     */
    public static Map<String, JSONArray> readFileManySheet(MultipartFile file) throws IOException {
        return readExcelManySheet(file, null);
    }

    private static <T> List<T> getBeanList(JSONArray array, Class<T> clazz)
        throws ReflectiveOperationException {
        List<T> list = new ArrayList<>();
        Map<Integer, String> uniqueKeyByRow = HashMap.newHashMap(16);
        for (int i = 0; i < array.size(); i++) {
            list.add(getBean(clazz, array.getJSONObject(i), uniqueKeyByRow));
        }
        return list;
    }

    /**
     * 获取每个对象的数据
     *
     * @param <T>        目标类型
     * @param c          目标类
     * @param obj        行数据
     * @param uniqueKeyByRow  唯一性映射（行号 -> 唯一键）
     * @return 填充后的对象
     * @throws ReflectiveOperationException 反射实例化失败时抛出
     */
    private static <T> T getBean(Class<T> c, JSONObject obj, Map<Integer, String> uniqueKeyByRow)
        throws ReflectiveOperationException {
        T t = c.newInstance();
        Field[] fields = c.getDeclaredFields();
        List<String> errorMessages = new ArrayList<>();
        boolean hasRowTipsField = false;
        StringBuilder uniqueBuilder = new StringBuilder();
        int rowNum = 0;
        for (Field field : fields) {
            String fieldName = field.getName();
            if (fieldName.equals(ROW_NUM)) {
                // 行号
                rowNum = obj.getInt(ROW_NUM);
                field.setAccessible(true);
                field.set(t, rowNum);
            } else if (fieldName.equals(ROW_TIPS)) {
                // 是否需要设置异常信息
                hasRowTipsField = true;
            } else if (fieldName.equals(ROW_DATA)) {
                // 原始数据
                field.setAccessible(true);
                field.set(t, obj.toString());
            } else {
                // 设置对应属性值
                setFieldValue(t, field, obj, uniqueBuilder, errorMessages);
            }
        }
        // 数据唯一性校验
        checkUniqueness(uniqueKeyByRow, uniqueBuilder, rowNum, errorMessages);
        // 失败处理
        if (errorMessages.isEmpty() && !hasRowTipsField) {
            return t;
        }
        // 设置错误信息
        String errMsg = String.join(";", errorMessages);
        for (Field field : fields) {
            if (field.getName().equals(ROW_TIPS)) {
                field.setAccessible(true);
                field.set(t, errMsg);
            }
        }
        return t;
    }

    /**
     * 校验当前行唯一键是否与历史行重复，重复则记录错误信息，否则登记到唯一性映射
     *
     * @param uniqueKeyByRow     唯一性映射（行号 -> 唯一键）
     * @param uniqueBuilder 当前行唯一键构建器
     * @param rowNum        当前行号
     * @param errorMessages    错误信息列表
     */
    private static void checkUniqueness(Map<Integer, String> uniqueKeyByRow,
        StringBuilder uniqueBuilder,
        int rowNum,
        List<String> errorMessages) {
        if (uniqueBuilder.isEmpty()) {
            return;
        }
        String uniqueKey = uniqueBuilder.toString();
        if (!uniqueKeyByRow.containsValue(uniqueKey)) {
            uniqueKeyByRow.put(rowNum, uniqueKey);
            return;
        }
        for (Entry<Integer, String> entry : uniqueKeyByRow.entrySet()) {
            if (entry.getValue().contentEquals(uniqueBuilder)) {
                errorMessages.add(String.format("数据唯一性校验失败,(%s)与第%s行重复)", uniqueKey,
                    entry.getKey()));
            }
        }
    }

    private static <T> void setFieldValue(T t,
        Field field,
        JSONObject obj,
        StringBuilder uniqueBuilder,
        List<String> errorMessages) {
        // 获取 ExcelImport 注解属性
        ExcelImport annotation = field.getAnnotation(ExcelImport.class);
        if (annotation == null) {
            return;
        }
        String cname = annotation.value();
        if (cname.trim().isEmpty()) {
            return;
        }
        // 获取具体值
        String val = null;
        if (obj.containsKey(cname)) {
            val = getString(obj.getStr(cname));
        }
        if (val == null) {
            return;
        }
        field.setAccessible(true);
        // 判断是否必填
        boolean require = annotation.required();
        if (require && val.isEmpty()) {
            errorMessages.add(String.format("[%s]不能为空", cname));
            return;
        }
        // 数据唯一性获取
        boolean unique = annotation.unique();
        if (unique) {
            if (!uniqueBuilder.isEmpty()) {
                uniqueBuilder.append("--").append(val);
            } else {
                uniqueBuilder.append(val);
            }
        }
        // 判断是否超过最大长度
        int maxLength = annotation.maxLength();
        if (maxLength > 0 && val.length() > maxLength) {
            errorMessages
                .add(String.format("[%s]长度不能超过%s个字符(当前%s个字符)", cname, maxLength, val.length()));
        }
        // 判断当前属性是否有映射关系
        val = matchKvValue(annotation, val, cname, errorMessages);
        if (val == null) {
            return;
        }
        // 其余情况根据类型赋值
        assignValueByType(t, field, val, cname, errorMessages);
    }

    /**
     * 匹配 kv 映射关系，不匹配时记录错误信息并返回 {@code null}
     *
     * @param annotation 字段上的 ExcelImport 注解
     * @param val        单元格值
     * @param cname      列名
     * @param errorMessages 错误信息列表
     * @return 映射后的值，不匹配返回 {@code null}
     */
    private static String matchKvValue(ExcelImport annotation,
        String val,
        String cname,
        List<String> errorMessages) {
        LinkedHashMap<String, String> entries = getKvMap(annotation.kv());
        if (entries.isEmpty()) {
            return val;
        }
        for (Entry<String, String> kvEntry : entries.entrySet()) {
            if (kvEntry.getValue().equals(val)) {
                return kvEntry.getKey();
            }
        }
        errorMessages.add(String.format("[%s]的值不正确(当前值为%s)", cname, val));
        return null;
    }

    /**
     * 根据字段类型进行赋值
     *
     * @param <T>       目标类型
     * @param t         目标对象
     * @param field     字段
     * @param val       单元格值
     * @param cname     列名
     * @param errorMessages 错误信息列表
     */
    private static <T> void assignValueByType(T t,
        Field field,
        String val,
        String cname,
        List<String> errorMessages) {
        String fieldClassName = field.getType().getSimpleName();
        try {
            if ("String".equalsIgnoreCase(fieldClassName)) {
                field.set(t, val);
            } else if ("boolean".equalsIgnoreCase(fieldClassName)) {
                field.set(t, Boolean.valueOf(val));
            } else if ("int".equalsIgnoreCase(fieldClassName) || "Integer".equals(fieldClassName)) {
                field.set(t, parseInteger(val, cname, errorMessages));
            } else if ("double".equalsIgnoreCase(fieldClassName)) {
                field.set(t, Double.valueOf(val));
            } else if ("long".equalsIgnoreCase(fieldClassName)) {
                field.set(t, Long.valueOf(val));
            } else if ("BigDecimal".equalsIgnoreCase(fieldClassName)) {
                field.set(t, new BigDecimal(val));
            } else if ("Date".equalsIgnoreCase(fieldClassName)) {
                field.set(t, parseDate(val));
            }
        } catch (Exception e) {
            LOGGER.error("Excel 字段赋值失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 解析整数字段值，格式不正确时记录错误信息并返回 {@code null}
     *
     * @param val        单元格值
     * @param cname      列名
     * @param errorMessages 错误信息列表
     * @return 解析后的整数，格式错误返回 {@code null}
     */
    private static Integer parseInteger(String val, String cname, List<String> errorMessages) {
        try {
            return Integer.valueOf(val);
        } catch (NumberFormatException e) {
            errorMessages.add(String.format("[%s]的值格式不正确(当前值为%s)", cname, val));
            return null;
        }
    }

    /**
     * 按日期时间格式解析，失败时回退到日期格式
     *
     * @param val 单元格值
     * @return 解析后的日期
     * @throws java.text.ParseException 解析失败时抛出
     */
    private static Date parseDate(String val) throws java.text.ParseException {
        try {
            return new SimpleDateFormat(DATE_FORMAT).parse(val);
        } catch (java.text.ParseException e) {
            return new SimpleDateFormat("yyyy-MM-dd").parse(val);
        }
    }

    /**
     * 读取 Excel 全部 sheet 的数据
     *
     * @param mFile       上传文件
     * @param file        磁盘文件
     * @return sheet 名称与行数据数组的映射
     * @throws IOException 读取文件失败
     */
    private static Map<String, JSONArray> readExcelManySheet(MultipartFile mFile, File file)
        throws IOException {
        Workbook book = getWorkbook(mFile, file);
        if (book == null) {
            return Collections.emptyMap();
        }
        Map<String, JSONArray> map = new LinkedHashMap<>();
        for (int i = 0; i < book.getNumberOfSheets(); i++) {
            Sheet sheet = book.getSheetAt(i);
            JSONArray arr = readSheet(sheet);
            map.put(sheet.getSheetName(), arr);
        }
        book.close();
        return map;
    }

    /**
     * 读取 Excel 第一个 sheet 的数据
     *
     * @param mFile       上传文件
     * @param file        磁盘文件
     * @return 以表头为键的行数据数组
     * @throws IOException 读取文件失败
     */
    private static JSONArray readExcel(MultipartFile mFile, File file) throws IOException {
        Workbook book = getWorkbook(mFile, file);
        if (book == null) {
            return new JSONArray();
        }
        JSONArray array = readSheet(book.getSheetAt(0));
        book.close();
        return array;
    }

    private static Workbook getWorkbook(MultipartFile mFile, File file) throws IOException {
        boolean fileNotExist = (file == null || !file.exists());
        if (mFile == null && fileNotExist) {
            return null;
        }
        // 解析表格数据
        try (InputStream in = mFile != null ? mFile.getInputStream() : new FileInputStream(file)) {
            String fileName = (mFile != null ? getString(mFile.getOriginalFilename())
                : file.getName()).toLowerCase();
            if (fileName.endsWith(XLSX)) {
                return new XSSFWorkbook(in);
            }
            if (fileName.endsWith(XLS)) {
                try (POIFSFileSystem poifsFileSystem = new POIFSFileSystem(in)) {
                    return new HSSFWorkbook(poifsFileSystem);
                }
            }
            return null;
        }
    }

    /**
     * 解析单个 sheet 为以表头为键的行数据数组
     *
     * @param sheet 工作表
     * @return 行数据数组
     */
    private static JSONArray readSheet(Sheet sheet) {
        // 首行下标
        int rowStart = sheet.getFirstRowNum();
        // 尾行下标
        int rowEnd = sheet.getLastRowNum();
        // 获取表头字段映射
        Map<Integer, String> fieldByColumnIndex = resolveHeadKeyMap(sheet.getRow(rowStart));
        // 如果表头没有数据则不进行解析
        if (fieldByColumnIndex.isEmpty()) {
            return new JSONArray();
        }
        // 如果首行与尾行相同，表明只有一行，返回表头数据
        if (rowStart == rowEnd) {
            return buildSingleHeaderRow(fieldByColumnIndex);
        }
        // 获取每行JSON对象的值
        JSONArray array = new JSONArray();
        for (int i = rowStart + 1; i <= rowEnd; i++) {
            Row eachRow = sheet.getRow(i);
            if (eachRow == null) {
                continue;
            }
            JSONObject obj = buildRowData(eachRow, i, fieldByColumnIndex);
            if (obj != null) {
                array.add(obj);
            }
        }
        return array;
    }

    /**
     * 解析表头行，返回单元格下标到字段名的映射；表头行不存在时返回空映射
     *
     * @param headRow 表头行
     * @return 单元格下标到字段名的映射
     */
    private static Map<Integer, String> resolveHeadKeyMap(Row headRow) {
        Map<Integer, String> fieldByColumnIndex = new HashMap<>();
        if (headRow == null) {
            return fieldByColumnIndex;
        }
        for (int j = headRow.getFirstCellNum(); j < headRow.getLastCellNum(); j++) {
            String val = getCellValue(headRow.getCell(j));
            if (val != null && !val.trim().isEmpty()) {
                fieldByColumnIndex.put(j, val);
            }
        }
        return fieldByColumnIndex;
    }

    /**
     * 构建仅有表头时的单行数据（字段值均为空串）
     *
     * @param fieldByColumnIndex 单元格下标到字段名的映射
     * @return 单行数据
     */
    private static JSONArray buildSingleHeaderRow(Map<Integer, String> fieldByColumnIndex) {
        JSONArray array = new JSONArray();
        JSONObject obj = new JSONObject();
        // 添加行号
        obj.putOnce(ROW_NUM, 1);
        for (Entry<Integer, String> keyEntry : fieldByColumnIndex.entrySet()) {
            obj.set(keyEntry.getValue(), "");
        }
        array.add(obj);
        return array;
    }

    /**
     * 构建一行数据；该行为空（无任何非空单元格）时返回 {@code null}
     *
     * @param eachRow  当前行
     * @param rowIndex 行下标
     * @param fieldByColumnIndex   单元格下标到字段名的映射
     * @return 行数据，空行返回 {@code null}
     */
    private static JSONObject buildRowData(Row eachRow, int rowIndex,
        Map<Integer, String> fieldByColumnIndex) {
        JSONObject obj = new JSONObject();
        // 添加行号
        obj.set(ROW_NUM, rowIndex + 1);
        boolean rowHasData = false;
        for (Entry<Integer, String> keyEntry : fieldByColumnIndex.entrySet()) {
            String val = getCellValue(eachRow.getCell(keyEntry.getKey()));
            // 存在非空数据时，表明该行非空行
            if (val != null && !val.isEmpty()) {
                rowHasData = true;
            }
            obj.set(keyEntry.getValue(), val);
        }
        return rowHasData ? obj : null;
    }

    private static String getCellValue(Cell cell) {
        // 空白或空
        if (cell == null || cell.getCellType() == CellType.BLANK) {
            return "";
        }
        // String类型
        if (cell.getCellType() == CellType.STRING) {
            String val = cell.getStringCellValue();
            if (val == null || val.trim().isEmpty()) {
                return "";
            }
            return val.trim();
        }
        // 数字类型
        if (cell.getCellType() == CellType.NUMERIC) {
            String s = cell.getNumericCellValue() + "";
            // 去掉尾巴上的小数点0
            if (Pattern.matches(".*\\.0*", s)) {
                return s.split("\\.")[0];
            } else {
                return s;
            }
        }
        // 布尔值类型
        if (cell.getCellType() == CellType.BOOLEAN) {
            return cell.getBooleanCellValue() + "";
        }
        // 错误类型
        return cell.getCellFormula();
    }

    /**
     * 导出 Excel 模板（sheet 名与文件名相同）
     *
     * @param response HTTP 响应
     * @param fileName 文件名
     * @param clazz    模板数据类型
     * @param <T>      模板数据类型
     */
    public static <T> void exportTemplate(HttpServletResponse response, String fileName,
        Class<T> clazz) {
        exportTemplate(response, fileName, fileName, clazz, false);
    }

    /**
     * 导出 Excel 模板
     *
     * @param response  HTTP 响应
     * @param fileName  文件名
     * @param sheetName sheet 名
     * @param clazz     模板数据类型
     * @param <T>       模板数据类型
     */
    public static <T> void exportTemplate(HttpServletResponse response,
        String fileName,
        String sheetName,
        Class<T> clazz) {
        exportTemplate(response, fileName, sheetName, clazz, false);
    }

    /**
     * 导出 Excel 模板（可指定是否包含示例数据）
     *
     * @param response          HTTP 响应
     * @param fileName          文件名
     * @param clazz             模板数据类型
     * @param isContainExample  是否包含示例数据
     * @param <T>               模板数据类型
     */
    public static <T> void exportTemplate(HttpServletResponse response,
        String fileName,
        Class<T> clazz,
        boolean isContainExample) {
        exportTemplate(response, fileName, fileName, clazz, isContainExample);
    }

    /**
     * 导出模板（自定义 sheet 名）
     *
     * @param <T>             模板数据类型
     * @param response        HTTP 响应
     * @param fileName        文件名
     * @param sheetName       sheet 名
     * @param clazz           模板类
     * @param isContainExample 是否包含示例行
     */
    public static <T> void exportTemplate(HttpServletResponse response,
        String fileName,
        String sheetName,
        Class<T> clazz,
        boolean isContainExample) {
        // 获取表头字段
        List<ExcelClassField> headFields = getExcelClassFieldList(clazz);
        // 获取表头数据和示例数据
        List<List<Object>> sheetData = new ArrayList<>();
        List<Object> head = new ArrayList<>();
        List<Object> example = new ArrayList<>();
        Map<Integer, List<String>> optionsByColumnIndex = new LinkedHashMap<>();
        for (int i = 0; i < headFields.size(); i++) {
            ExcelClassField each = headFields.get(i);
            head.add(each.getName());
            example.add(each.getExample());
            Map<String, String> entries = each.getKvMap();
            if (entries != null && !entries.isEmpty()) {
                optionsByColumnIndex.put(i, new ArrayList<>(entries.values()));
            }
        }
        sheetData.add(head);
        if (isContainExample) {
            sheetData.add(example);
        }
        // 导出数据
        export(response, fileName, sheetName, sheetData, optionsByColumnIndex);
    }

    private static <T> List<ExcelClassField> getExcelClassFieldList(Class<T> clazz) {
        // 解析所有字段，按排序号分组
        Field[] fields = clazz.getDeclaredFields();
        Map<Integer, List<ExcelClassField>> groupedBySort = new LinkedHashMap<>();
        boolean hasExportAnnotation = collectClassFields(fields, groupedBySort);
        // 无导出注解时，直接返回未注解字段（sort 为 0）
        if (!hasExportAnnotation) {
            return new ArrayList<>(groupedBySort.get(0));
        }
        // 按排序号升序组装带注解的表头字段
        return assembleHeadFields(groupedBySort);
    }

    /**
     * 解析所有字段并按排序号分组，返回是否存在带有 {@code @ExcelExport} 注解的字段
     *
     * @param fields        字段数组
     * @param groupedBySort 按排序号分组的字段映射
     * @return 是否存在带注解的字段
     */
    private static boolean collectClassFields(Field[] fields,
        Map<Integer, List<ExcelClassField>> groupedBySort) {
        boolean hasExportAnnotation = false;
        for (Field field : fields) {
            ExcelClassField cf = getExcelClassField(field);
            if (cf.getHasAnnotation() == 1) {
                hasExportAnnotation = true;
            }
            groupedBySort.computeIfAbsent(cf.getSort(), k -> new ArrayList<>()).add(cf);
        }
        return hasExportAnnotation;
    }

    /**
     * 按排序号升序组装带有 {@code @ExcelExport} 注解的表头字段
     *
     * @param groupedBySort 按排序号分组的字段映射
     * @return 表头字段列表
     */
    private static List<ExcelClassField> assembleHeadFields(
        Map<Integer, List<ExcelClassField>> groupedBySort) {
        List<Integer> sortKeys = new ArrayList<>(groupedBySort.keySet());
        sortKeys.sort(Comparator.naturalOrder());
        List<ExcelClassField> headFields = new ArrayList<>();
        for (Integer sort : sortKeys) {
            for (ExcelClassField cf : groupedBySort.get(sort)) {
                if (cf.getHasAnnotation() == 1) {
                    headFields.add(cf);
                }
            }
        }
        return headFields;
    }

    private static ExcelClassField getExcelClassField(Field field) {
        ExcelClassField cf = new ExcelClassField();
        String fieldName = field.getName();
        cf.setFieldName(fieldName);
        ExcelExport annotation = field.getAnnotation(ExcelExport.class);
        // 无 ExcelExport 注解情况
        if (annotation == null) {
            cf.setHasAnnotation(0);
            cf.setName(fieldName);
            cf.setSort(0);
            return cf;
        }
        // 有 ExcelExport 注解情况
        cf.setHasAnnotation(1);
        cf.setName(annotation.value());
        String example = getString(annotation.example());
        if (!example.isEmpty()) {
            if (isNumeric(example) && example.length() < 8) {
                cf.setExample(Double.valueOf(example));
            } else {
                cf.setExample(example);
            }
        } else {
            cf.setExample("");
        }
        cf.setSort(annotation.sort());
        // 解析映射
        String kv = getString(annotation.kv());
        cf.setKvMap(getKvMap(kv));
        return cf;
    }

    private static LinkedHashMap<String, String> getKvMap(String kv) {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        if (kv.isEmpty()) {
            return entries;
        }
        String[] kvs = kv.split(";");
        for (String each : kvs) {
            String[] eachKv = getString(each).split("-");
            if (eachKv.length == 2) {
                String k = eachKv[0];
                String v = eachKv[1];
                if (!k.isEmpty() && !v.isEmpty()) {
                    entries.put(k, v);
                }
            }
        }
        return entries;
    }

    /**
     * 导出表格到本地
     *
     * @param file      本地文件对象
     * @param sheetData 导出数据
     */
    public static void exportFile(File file, List<List<Object>> sheetData) {
        if (file == null) {
            LOGGER.warn("Excel 文件创建失败，跳过导出");
            return;
        }
        if (sheetData == null) {
            sheetData = new ArrayList<>();
        }
        Map<String, List<List<Object>>> map = new HashMap<>();
        map.put(file.getName(), sheetData);
        export(null, file, file.getName(), map, null);
    }

    /**
     * 导出表格到本地
     *
     * @param <T>      导出数据类型
     * @param filePath 文件父路径（如：D:/doc/excel/）
     * @param fileName 文件名称（不带尾缀，如：学生表）
     * @param list     导出数据
     * @return 本地文件对象
     * @throws IOException IO异常
     */
    public static <T> File exportFile(String filePath, String fileName, List<T> list)
        throws IOException {
        File file = getFile(filePath, fileName);
        List<List<Object>> sheetData = getSheetData(list);
        exportFile(file, sheetData);
        return file;
    }

    /**
     * 获取文件
     *
     * @param filePath filePath 文件父路径（如：D:/doc/excel/）
     * @param fileName 文件名称（不带尾缀，如：用户表）
     * @return 本地File文件对象
     */
    private static File getFile(String filePath, String fileName) throws IOException {
        String dirPath = getString(filePath);
        String fileFullPath;
        if (dirPath.isEmpty()) {
            fileFullPath = fileName;
        } else {
            // 判定文件夹是否存在，如果不存在，则级联创建
            File dirFile = new File(dirPath);
            if (!dirFile.exists()) {
                boolean mkdirs = dirFile.mkdirs();
                if (!mkdirs) {
                    return null;
                }
            }
            // 获取文件夹全名
            if (dirPath.endsWith(String.valueOf(LEAN_LINE))) {
                fileFullPath = dirPath + fileName + XLSX;
            } else {
                fileFullPath = dirPath + LEAN_LINE + fileName + XLSX;
            }
        }
        File file = new File(fileFullPath);
        if (!file.exists()) {
            boolean result = file.createNewFile();
            if (!result) {
                return null;
            }
        }
        return file;
    }

    private static <T> List<List<Object>> getSheetData(List<T> list) {
        // 获取表头字段
        List<ExcelClassField> excelClassFields = getExcelClassFieldList(list.get(0).getClass());
        List<String> headFields = new ArrayList<>();
        List<Object> head = new ArrayList<>();
        Map<String, ExcelClassField> fieldByName = new HashMap<>();
        for (ExcelClassField each : excelClassFields) {
            String fieldName = each.getFieldName();
            headFields.add(fieldName);
            fieldByName.put(fieldName, each);
            head.add(each.getName());
        }
        // 添加表头名称
        List<List<Object>> sheetData = new ArrayList<>();
        sheetData.add(head);
        // 获取表数据
        for (T t : list) {
            Map<String, Object> fieldData = getFieldDataMap(t);
            Set<String> fieldDataKeys = fieldData.keySet();
            List<Object> row = new ArrayList<>();
            for (String headField : headFields) {
                if (fieldDataKeys.contains(headField)) {
                    Object data = fieldData.get(headField);
                    if (data == null) {
                        row.add("");
                    } else {
                        addCellValue(row, fieldByName.get(headField), data);
                    }
                }
            }
            sheetData.add(row);
        }
        return sheetData;
    }

    /**
     * 根据字段映射关系将数据转换为单元格值并追加到当前行
     *
     * @param row  当前行数据
     * @param cf   表头字段映射配置
     * @param data 字段值
     */
    private static void addCellValue(List<Object> row, ExcelClassField cf, Object data) {
        // 判断是否有映射关系
        Map<String, String> entries = cf.getKvMap();
        if (entries == null || entries.isEmpty()) {
            row.add(data);
            return;
        }
        String val = entries.get(data.toString());
        if (isNumeric(val)) {
            row.add(Double.valueOf(val));
        } else {
            row.add(val);
        }
    }

    private static <T> Map<String, Object> getFieldDataMap(T t) {
        Map<String, Object> map = new HashMap<>();
        Field[] fields = t.getClass().getDeclaredFields();
        try {
            for (Field field : fields) {
                String fieldName = field.getName();
                field.setAccessible(true);
                Object object = field.get(t);
                map.put(fieldName, object);
            }
        } catch (IllegalArgumentException | IllegalAccessException e) {
            LOGGER.error("读取实体字段值失败: {}", e.getMessage(), e);
        }
        return map;
    }

    /**
     * 导出空文件
     *
     * @param response HTTP 响应
     * @param fileName 文件名
     */
    public static void exportEmpty(HttpServletResponse response, String fileName) {
        List<List<Object>> sheetData = new ArrayList<>();
        List<Object> head = new ArrayList<>();
        head.add("导出无数据");
        sheetData.add(head);
        export(response, fileName, sheetData);
    }

    /**
     * 导出包含多个 sheet 的 Excel 文件
     *
     * @param response HTTP 响应
     * @param fileName 文件名
     * @param sheetMap sheet 名称与行数据的映射
     */
    public static void exportManySheet(HttpServletResponse response,
        String fileName,
        Map<String, List<List<Object>>> sheetMap) {
        export(response, null, fileName, sheetMap, null);
    }

    /**
     * 导出 Excel 数据（sheet 名与文件名相同）
     *
     * @param response      HTTP 响应
     * @param fileName      文件名
     * @param sheetDataList 行数据列表
     */
    public static void export(HttpServletResponse response, String fileName,
        List<List<Object>> sheetDataList) {
        export(response, fileName, fileName, sheetDataList, null);
    }

    /**
     * 导出 Excel 数据
     *
     * @param response      HTTP 响应
     * @param fileName      文件名
     * @param sheetName     sheet 名
     * @param sheetDataList 行数据列表
     */
    public static void export(HttpServletResponse response,
        String fileName,
        String sheetName,
        List<List<Object>> sheetDataList) {
        export(response, fileName, sheetName, sheetDataList, null);
    }

    /**
     * 导出（自定义 sheet 名与下拉列表数据）
     *
     * @param response      HTTP 响应
     * @param fileName      文件名
     * @param sheetName     sheet 名
     * @param sheetDataList 导出数据
     * @param selectMap     下拉列表数据（列下标 -> 选项）
     */
    public static void export(HttpServletResponse response,
        String fileName,
        String sheetName,
        List<List<Object>> sheetDataList,
        Map<Integer, List<String>> selectMap) {

        Map<String, List<List<Object>>> map = new HashMap<>();
        map.put(sheetName, sheetDataList);
        export(response, null, fileName, map, selectMap);
    }

    /**
     * 按模板导出列表数据
     *
     * @param <T>      导出数据类型
     * @param <K>      模板类型
     * @param response HTTP 响应
     * @param fileName 文件名
     * @param list     导出数据
     * @param template 模板类
     */
    public static <T, K> void export(HttpServletResponse response, String fileName, List<T> list,
        Class<K> template) {
        // list 是否为空
        boolean lisIsEmpty = list == null || list.isEmpty();
        // 如果模板数据为空，且导入的数据为空，则导出空文件
        if (template == null && lisIsEmpty) {
            exportEmpty(response, fileName);
            return;
        }
        // 如果 list 数据，则导出模板数据
        if (lisIsEmpty) {
            exportTemplate(response, fileName, template);
            return;
        }
        // 导出数据
        List<List<Object>> sheetData = getSheetData(list);
        export(response, fileName, sheetData);
    }

    /**
     * 导出带下拉列表的 Excel 数据（sheet 名与文件名相同）
     *
     * @param response      HTTP 响应
     * @param fileName      文件名
     * @param sheetDataList 行数据列表
     * @param selectMap     列下标与下拉选项列表的映射
     */
    public static void export(HttpServletResponse response,
        String fileName,
        List<List<Object>> sheetDataList,
        Map<Integer, List<String>> selectMap) {
        export(response, fileName, fileName, sheetDataList, selectMap);
    }

    /**
     * 将多 sheet 数据写入 Excel 并输出到响应或文件
     *
     * @param response              HTTP 响应
     * @param file                  目标文件，为空时写入响应
     * @param fileName              文件名
     * @param sheetsByName          sheet 名称与行数据的映射
     * @param optionsByColumnIndex  列下标与下拉选项列表的映射
     */
    private static void export(HttpServletResponse response,
        File file,
        String fileName,
        Map<String, List<List<Object>>> sheetsByName,
        Map<Integer, List<String>> optionsByColumnIndex) {
        // 整个 Excel 表格 book 对象
        SXSSFWorkbook book = new SXSSFWorkbook();
        // 每个 Sheet 页
        for (Entry<String, List<List<Object>>> entry : sheetsByName.entrySet()) {
            renderSheet(book, entry.getKey(), entry.getValue(), optionsByColumnIndex);
        }
        // 写数据
        writeWorkbook(response, file, fileName, book);
    }

    /**
     * 渲染单个 Sheet：创建表头/数据行单元格、合并单元格并设置下拉列表
     *
     * @param book                 工作簿
     * @param sheetName            sheet 名
     * @param sheetData            导出数据
     * @param optionsByColumnIndex 下拉列表数据（列下标 -> 选项）
     */
    private static void renderSheet(SXSSFWorkbook book,
        String sheetName,
        List<List<Object>> sheetData,
        Map<Integer, List<String>> optionsByColumnIndex) {
        Sheet sheet = book.createSheet(sheetName);
        Drawing<?> patriarch = sheet.createDrawingPatriarch();
        CellStyle headStyle = createHeadStyle(book);
        CellStyle rowStyle = createRowStyle(book);
        // 设置表格列宽度（默认为15个字节）
        sheet.setDefaultColumnWidth(15);
        int[][] mergeArray = buildMergeArray(book, sheet, patriarch, sheetData, headStyle,
            rowStyle);
        // 合并单元格
        mergeCells(sheet, mergeArray);
        // 设置下拉列表
        setSelect(sheet, optionsByColumnIndex);
    }

    /**
     * 创建表头单元格样式（灰色底、居中）
     *
     * @param book 工作簿
     * @return 单元格样式
     */
    private static CellStyle createHeadStyle(SXSSFWorkbook book) {
        CellStyle headStyle = book.createCellStyle();
        headStyle.setFillForegroundColor(IndexedColors.GREY_80_PERCENT.index);
        headStyle.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        headStyle.setAlignment(HorizontalAlignment.CENTER);
        headStyle.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.index);
        return headStyle;
    }

    /**
     * 创建表身单元格样式（居中）
     *
     * @param book 工作簿
     * @return 单元格样式
     */
    private static CellStyle createRowStyle(SXSSFWorkbook book) {
        CellStyle rowStyle = book.createCellStyle();
        rowStyle.setAlignment(HorizontalAlignment.CENTER);
        rowStyle.setVerticalAlignment(VerticalAlignment.CENTER);
        return rowStyle;
    }

    /**
     * 逐行逐单元格写入数据，并返回单元格合并算法数组
     *
     * @param book      工作簿
     * @param sheet     当前 sheet 页
     * @param patriarch 绘图容器
     * @param sheetData 导出数据
     * @param headStyle 表头样式
     * @param rowStyle  表身样式
     * @return 单元格合并算法数组
     */
    private static int[][] buildMergeArray(SXSSFWorkbook book,
        Sheet sheet,
        Drawing<?> patriarch,
        List<List<Object>> sheetData,
        CellStyle headStyle,
        CellStyle rowStyle) {
        int rowLength = sheetData.size();
        int columnLength = sheetData.get(0).size();
        int[][] mergeArray = new int[rowLength][columnLength];
        for (int i = 0; i < rowLength; i++) {
            Row row = sheet.createRow(i);
            List<Object> rowData = sheetData.get(i);
            for (int j = 0; j < rowData.size(); j++) {
                Object o = rowData.get(j);
                int v = 0;
                if (o instanceof URL url) {
                    // 如果要导出图片的话, 链接需要传递 URL 对象
                    setCellPicture(book, row, patriarch, i, j, url);
                } else {
                    Cell cell = row.createCell(j);
                    // 第一行为表头行，采用灰色底背景；其他行为数据行，默认白底色
                    CellStyle style = (i == 0) ? headStyle : rowStyle;
                    v = setCellValue(cell, o, style);
                }
                mergeArray[i][j] = v;
            }
        }
        return mergeArray;
    }

    /**
     * 将工作簿写入 HTTP 响应（前端导出）或本地文件
     *
     * @param response HTTP 响应（为空时写入本地文件）
     * @param file     本地文件
     * @param fileName 文件名
     * @param book     工作簿
     */
    private static void writeWorkbook(HttpServletResponse response,
        File file,
        String fileName,
        SXSSFWorkbook book) {
        if (response != null) {
            // 前端导出
            try {
                write(response, book, fileName);
            } catch (IOException e) {
                LOGGER.error("导出 Excel 写入响应失败: {}", e.getMessage(), e);
            }
            return;
        }
        // 本地导出
        try (FileOutputStream fos = new FileOutputStream(file);
            ByteArrayOutputStream ops = new ByteArrayOutputStream()) {
            book.write(ops);
            fos.write(ops.toByteArray());
        } catch (Exception e) {
            LOGGER.error("导出 Excel 写入本地文件失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 合并当前Sheet页的单元格
     *
     * @param sheet      当前 sheet 页
     * @param mergeArray 合并单元格算法
     */
    private static void mergeCells(Sheet sheet, int[][] mergeArray) {
        // 横向合并
        for (int x = 0; x < mergeArray.length; x++) {
            mergeColumnsInRow(sheet, x, mergeArray[x]);
        }
        // 纵向合并
        for (int y = 0; y < mergeArray[0].length; y++) {
            mergeRowsInColumn(sheet, y, mergeArray);
        }
    }

    /**
     * 合并指定行中连续的列合并标记单元格
     *
     * @param sheet         当前 sheet 页
     * @param rowIndex      行下标
     * @param rowMergeFlags 行内合并标记数组
     */
    private static void mergeColumnsInRow(Sheet sheet, int rowIndex, int[] rowMergeFlags) {
        int start = 0;
        int end = 0;
        for (int y = 0; y < rowMergeFlags.length; y++) {
            if (rowMergeFlags[y] == CELL_COLUMN_MERGE) {
                if (start == 0) {
                    start = y;
                }
                end = y;
            } else if (start > 0) {
                sheet.addMergedRegion(new CellRangeAddress(rowIndex, rowIndex, (start - 1), end));
                start = 0;
                end = 0;
            }
        }
        if (start > 0) {
            sheet.addMergedRegion(new CellRangeAddress(rowIndex, rowIndex, (start - 1), end));
        }
    }

    /**
     * 合并指定列中连续的行合并标记单元格
     *
     * @param sheet       当前 sheet 页
     * @param columnIndex 列下标
     * @param mergeArray  合并单元格算法数组
     */
    private static void mergeRowsInColumn(Sheet sheet, int columnIndex, int[][] mergeArray) {
        int start = 0;
        int end = 0;
        for (int x = 0; x < mergeArray.length; x++) {
            if (mergeArray[x][columnIndex] == CELL_ROW_MERGE) {
                if (start == 0) {
                    start = x;
                }
                end = x;
            } else if (start > 0) {
                sheet.addMergedRegion(new CellRangeAddress((start - 1), end, columnIndex,
                    columnIndex));
                start = 0;
                end = 0;
            }
        }
        if (start > 0) {
            sheet.addMergedRegion(new CellRangeAddress((start - 1), end, columnIndex, columnIndex));
        }
    }

    /**
     * 将工作簿以附件形式写入 HTTP 响应
     *
     * @param response    HTTP 响应
     * @param book        工作簿
     * @param fileName    文件名
     * @throws IOException 写出响应失败
     */
    private static void write(HttpServletResponse response, SXSSFWorkbook book, String fileName)
        throws IOException {
        response
            .setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setCharacterEncoding("utf-8");
        String name = new String(fileName.getBytes("GBK"), StandardCharsets.ISO_8859_1) + XLSX;
        response.addHeader("Content-Disposition", "attachment;filename=" + name);
        ServletOutputStream out = response.getOutputStream();
        book.write(out);
        out.flush();
        out.close();
    }

    private static int setCellValue(Cell cell, Object o, CellStyle style) {
        // 设置样式
        cell.setCellStyle(style);
        // 数据为空时
        if (o == null) {
            cell.setCellType(CellType.STRING);
            cell.setCellValue("");
            return CELL_OTHER;
        }
        // 是否为字符串
        if (o instanceof String) {
            String s = o.toString();
            // 当数字类型长度超过8位时，改为字符串类型显示（Excel数字超过一定长度会显示为科学计数法）
            if (isNumeric(s) && s.length() < 8) {
                cell.setCellType(CellType.NUMERIC);
                cell.setCellValue(Double.parseDouble(s));
                return CELL_OTHER;
            } else {
                cell.setCellType(CellType.STRING);
                cell.setCellValue(s);
            }
            if (s.equals(ROW_MERGE)) {
                return CELL_ROW_MERGE;
            } else if (s.equals(COLUMN_MERGE)) {
                return CELL_COLUMN_MERGE;
            } else {
                return CELL_OTHER;
            }
        }
        // 是否为字符串
        if (o instanceof Integer || o instanceof Long || o instanceof Double
            || o instanceof Float) {
            cell.setCellType(CellType.NUMERIC);
            cell.setCellValue(Double.parseDouble(o.toString()));
            return CELL_OTHER;
        }
        // 是否为Boolean
        if (o instanceof Boolean booleanValue) {
            cell.setCellType(CellType.BOOLEAN);
            cell.setCellValue(booleanValue);
            return CELL_OTHER;
        }
        // 如果是BigDecimal，则默认3位小数
        if (o instanceof BigDecimal bigDecimal) {
            cell.setCellType(CellType.NUMERIC);
            cell.setCellValue(bigDecimal.setScale(3, RoundingMode.HALF_UP).doubleValue());
            return CELL_OTHER;
        }
        // 如果是Date数据，则显示格式化数据
        if (o instanceof Date date) {
            cell.setCellType(CellType.STRING);
            cell.setCellValue(formatDate(date));
            return CELL_OTHER;
        }
        // 如果是其他，则默认字符串类型
        cell.setCellType(CellType.STRING);
        cell.setCellValue(o.toString());
        return CELL_OTHER;
    }

    private static void setCellPicture(SXSSFWorkbook wb, Row sr, Drawing<?> patriarch, int x, int y,
        URL url) {
        // 设置图片宽高
        sr.setHeight((short) (IMG_WIDTH * IMG_HEIGHT));
        // （jdk1.7版本try中定义流可自动关闭）
        try (InputStream is = url.openStream();
            ByteArrayOutputStream outputStream = new ByteArrayOutputStream()) {
            byte[] buff = new byte[BYTES_DEFAULT_LENGTH];
            int rc;
            while ((rc = is.read(buff, 0, BYTES_DEFAULT_LENGTH)) > 0) {
                outputStream.write(buff, 0, rc);
            }
            // 设置图片位置
            XSSFClientAnchor anchor = new XSSFClientAnchor(0, 0, 0, 0, y, x, y + 1, x + 1);
            // 设置这个，图片会自动填满单元格的长宽
            anchor.setAnchorType(AnchorType.MOVE_AND_RESIZE);
            patriarch.createPicture(anchor,
                wb.addPicture(outputStream.toByteArray(), Workbook.PICTURE_TYPE_JPEG));
        } catch (Exception e) {
            LOGGER.error("写入 Excel 单元格图片失败: {}", e.getMessage(), e);
        }
    }

    /**
     * 将日期格式化为 yyyy-MM-dd HH:mm:ss，空值返回空字符串
     *
     * @param date 日期
     * @return 格式化后的日期字符串
     */
    private static String formatDate(Date date) {
        if (date == null) {
            return "";
        }
        SimpleDateFormat format = new SimpleDateFormat(DATE_FORMAT);
        return format.format(date);
    }

    private static void setSelect(Sheet sheet,
        Map<Integer, List<String>> optionsByColumnIndex) {
        if (optionsByColumnIndex == null || optionsByColumnIndex.isEmpty()) {
            return;
        }
        Set<Entry<Integer, List<String>>> entries = optionsByColumnIndex.entrySet();
        for (Entry<Integer, List<String>> entry : entries) {
            int y = entry.getKey();
            List<String> list = entry.getValue();
            if (list == null || list.isEmpty()) {
                continue;
            }
            String[] arr = new String[list.size()];
            for (int i = 0; i < list.size(); i++) {
                arr[i] = list.get(i);
            }
            DataValidationHelper helper = sheet.getDataValidationHelper();
            CellRangeAddressList addressList = new CellRangeAddressList(1, 65000, y, y);
            DataValidationConstraint dvc = helper.createExplicitListConstraint(arr);
            DataValidation dv = helper.createValidation(dvc, addressList);
            if (dv instanceof HSSFDataValidation) {
                dv.setSuppressDropDownArrow(false);
            } else {
                dv.setSuppressDropDownArrow(true);
                dv.setShowErrorBox(true);
            }
            sheet.addValidationData(dv);
        }
    }

    /**
     * 判断字符串是否为数字或 0.0
     *
     * @param str 字符串
     * @return 是否为数字
     */
    private static boolean isNumeric(String str) {
        if (Objects.nonNull(str) && "0.0".equals(str)) {
            return true;
        }
        for (int i = str.length(); --i >= 0;) {
            if (!Character.isDigit(str.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String getString(String s) {
        if (s == null) {
            return "";
        }
        if (s.isEmpty()) {
            return s;
        }
        return s.trim();
    }

}
