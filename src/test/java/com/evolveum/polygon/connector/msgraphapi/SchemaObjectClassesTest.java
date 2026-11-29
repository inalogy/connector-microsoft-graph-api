package com.evolveum.polygon.connector.msgraphapi;

import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.OperationOptions;
import org.identityconnectors.framework.common.objects.Schema;
import org.json.JSONArray;
import org.json.JSONObject;
import org.testng.annotations.Test;

import static org.testng.AssertJUnit.assertNotNull;

@Test(groups = "unit")
public class SchemaObjectClassesTest {

    @Test
    public void testStaticObjectClassesPresent() {
        Schema schema = new MockGraphEndpoint(null).getSchemaTranslator().getConnIdSchema();

        assertObjectClass(schema, ObjectClass.ACCOUNT_NAME);
        assertObjectClass(schema, ObjectClass.GROUP_NAME);
        assertObjectClass(schema, RoleProcessing.ROLE_NAME);
        assertObjectClass(schema, LicenseProcessing.OBJECT_CLASS_NAME);
        assertObjectClass(schema, ServicePrincipalProcessing.OBJECT_CLASS_NAME);
    }

    @Test
    public void testDiscoveredListObjectClassPresent() {
        Schema schema = new SchemaDiscoveryGraphEndpoint().getSchemaTranslator().getConnIdSchema();

        assertObjectClass(schema, "site-name~list-name");
    }

    private static void assertObjectClass(Schema schema, String objectClassType) {
        assertNotNull("Object class is missing: " + objectClassType,
                schema.findObjectClassInfo(objectClassType));
    }

    private static class SchemaDiscoveryGraphEndpoint extends MockGraphEndpoint {

        private SchemaDiscoveryGraphEndpoint() {
            super(discoveryConfiguration());
        }

        private static MSGraphConfiguration discoveryConfiguration() {
            MSGraphConfiguration configuration = new MSGraphConfiguration();
            configuration.setDiscoverSchema(true);
            return configuration;
        }

        @Override
        protected JSONArray executeListRequest(
                String path, String customQuery, OperationOptions options, boolean paging) {
            return switch (path) {
                case "/sites" -> new JSONArray()
                        .put(new JSONObject()
                                .put("id", "site-id")
                                .put("name", "site-name")
                                .put("isPersonalSite", false));
                case "/sites/site-id/lists" -> new JSONArray()
                        .put(new JSONObject()
                                .put("id", "list-id")
                                .put("name", "list-name"));
                case "/sites/site-id/lists/list-id/columns" -> new JSONArray()
                        .put(new JSONObject()
                                .put("name", "Title")
                                .put("readOnly", false)
                                .put("required", false));
                default -> throw new AssertionError("Unexpected Graph path: " + path);
            };
        }
    }
}
