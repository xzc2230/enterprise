# Legacy API unification findings

- Legacy /version/upload used global aws.s3 configuration and did not register files in the file center.
- Legacy /version/config wrote tb_version_config, while current client reads releases for a merchant with a default project.
- Current local-demo default is project 1 (test/guiyin); test02 is project 2 using configuration 3. Test publishing in project 2 does not change default-project client reads. Do not change live defaults to make tests pass.
- Preserve legacy positive IDs through a durable mapping; do not interpret stale config IDs as unrelated release IDs.
- Legacy role permissions need explicit OR alternatives plus original project scope, including project/file selection endpoints.
- Existing /api/aws upload/release routes remain compatible aliases. Only current page upload/release calls move to old namespace; storage, directories and billing have no old equivalents.
