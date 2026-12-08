package ulcambridge.foundations.viewer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpServletResponse;
import ulcambridge.foundations.viewer.dao.CollectionsDao;
import ulcambridge.foundations.viewer.dao.MockCollectionsDao;
import ulcambridge.foundations.viewer.model.Collection;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static com.google.common.truth.Truth.assertThat;

public class SitemapTest {

    private static final URI ROOT_URL = URI.create("https://cudl.example.com/");

    @TempDir
    Path releaseDir;

    private Path jsonDir;

    @BeforeEach
    void setUp() throws IOException {
        jsonDir = Files.createDirectory(releaseDir.resolve("json"));
        Files.createDirectory(releaseDir.resolve("collections"));
        Files.createFile(releaseDir.resolve("collections").resolve("test-collection.collection.json"));
    }

    private SiteViewController controller(CollectionsDao dao) {
        return new SiteViewController(new CollectionFactory(dao, "true", jsonDir, ""), "./html", null, ROOT_URL);
    }

    private SiteViewController controllerWithItems(String... itemIds) throws IOException {
        for (String itemId : itemIds) {
            Files.createFile(jsonDir.resolve(itemId + ".json"));
        }
        return controller(new CollectionsDao() {
            @Override
            public List<String> getCollectionIds() {
                return List.of("test-collection");
            }

            @Override
            public Collection getCollection(String id) {
                return new Collection("test-collection", "Test", new ArrayList<>(Arrays.asList(itemIds)),
                    "collections/test-collection/summary.html",
                    "collections/test-collection/sponsors.html",
                    "virtual", null, "");
            }
        });
    }

    /** One more item than fits in a single file, listed in reverse order. */
    private static String[] itemsSpanningTwoFiles() {
        String[] itemIds = new String[SiteViewController.SITEMAP_ITEMS_PER_FILE + 1];
        for (int i = 0; i < itemIds.length; i++) {
            itemIds[i] = String.format("MS-TEST-%05d", itemIds.length - 1 - i);
        }
        return itemIds;
    }

    @Test
    public void robotsDisallowsSearchAndAssetsAndPointsAtSitemap() throws IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        controller(new MockCollectionsDao()).handleRobots(response);

        assertThat(response.getContentAsString()).isEqualTo(String.join("\n",
            "User-agent: *",
            "Disallow: /search",
            "Disallow: /ui/",
            "Disallow: /img/",
            "Disallow: /images/",
            "Disallow: /themeui/",
            "Disallow: /mirador-ui/",
            "Disallow: /document-views/",
            "Disallow: /models/",
            "Disallow: /embed/",
            "",
            "Sitemap: https://cudl.example.com/sitemap.xml",
            ""));
    }

    @Test
    public void indexListsPagesAndEachItemFile() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        controllerWithItems(itemsSpanningTwoFiles()).handleSitemapIndex(response);

        String xml = response.getContentAsString();
        assertThat(xml).contains("<sitemapindex xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">");
        assertThat(xml).contains("<loc>https://cudl.example.com/sitemap-pages.xml</loc>");
        assertThat(xml).contains("<loc>https://cudl.example.com/sitemap-items-1.xml</loc>");
        assertThat(xml).contains("<loc>https://cudl.example.com/sitemap-items-2.xml</loc>");
        assertThat(xml).doesNotContain("sitemap-items-3.xml");
    }

    @Test
    public void itemFilesSplitTheSortedItemsAtTheFileLimit() throws Exception {
        SiteViewController controller = controllerWithItems(itemsSpanningTwoFiles());

        MockHttpServletResponse first = new MockHttpServletResponse();
        controller.handleSitemapItems(1, first);
        MockHttpServletResponse second = new MockHttpServletResponse();
        controller.handleSitemapItems(2, second);

        assertThat(first.getContentAsString())
            .contains("<loc>https://cudl.example.com/view/MS-TEST-00000</loc>");
        assertThat(first.getContentAsString()).doesNotContain("MS-TEST-10000");
        assertThat(second.getContentAsString()).contains(
            "<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">"
                + "<url><loc>https://cudl.example.com/view/MS-TEST-10000</loc></url></urlset>");
    }

    @Test
    public void itemFileOutsideTheRangeIsNotFound() throws Exception {
        SiteViewController controller = controllerWithItems("MS-ADD-04004");

        MockHttpServletResponse beyond = new MockHttpServletResponse();
        controller.handleSitemapItems(2, beyond);
        MockHttpServletResponse zero = new MockHttpServletResponse();
        controller.handleSitemapItems(0, zero);

        assertThat(beyond.getStatus()).isEqualTo(404);
        assertThat(zero.getStatus()).isEqualTo(404);
    }

    @Test
    public void pagesFileListsStaticPagesAndCollections() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        controllerWithItems("MS-ADD-04004").handleSitemapPages(response);

        String xml = response.getContentAsString();
        assertThat(xml).contains("<loc>https://cudl.example.com/</loc>");
        assertThat(xml).contains("<loc>https://cudl.example.com/about/</loc>");
        assertThat(xml).contains("<loc>https://cudl.example.com/collections/</loc>");
        assertThat(xml).contains("<loc>https://cudl.example.com/collections/test-collection</loc>");
    }
}
