-- 可选演示数据（生产环境请删除或勿挂载本文件）

INSERT INTO tb_version_merchant (merchant_no, version_api_path, api_base_url, status, remark, create_by, update_by)
SELECT 'M10001', '/api/v1/version', 'https://api.example.com', 1, 'demo', 'system', 'system'
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM tb_version_merchant WHERE merchant_no = 'M10001' LIMIT 1);
