package ulcambridge.foundations.viewer;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.Assert;
import ulcambridge.foundations.viewer.dao.CollectionsDao;
import ulcambridge.foundations.viewer.dao.CollectionsJSONDao;
import ulcambridge.foundations.viewer.model.Collection;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Collectors;


@Component
public class CollectionFactory {

    private Map<String, Collection> collections = Collections.emptyMap();
    private List<Collection> rootCollections = Collections.emptyList();
    private CollectionsDao collectionsDao;
    private Set<String> allItemIds = Collections.emptySet();
    private final String cachingEnabled;
    private final Path jsonDirPath;
    private final Path unreleasedItemJSONDirectory;
    // Read on request threads by getCollectionFromId, republished by init().
    private volatile Set<String> jsonFiles;
    private volatile Set<String> jsonDirFiles;
    private final Path collectionsDirPath;
    private volatile List<String> sitemapItemIds = Collections.emptyList();
    private volatile List<String> sitemapCollectionIds = Collections.emptyList();

    @Autowired
    public CollectionFactory(CollectionsDao dao,
                             @Value("${caching.enabled:true}") String cachingEnabled,
                             @Qualifier("itemJSON") Path jsonDirPath,
                             @Value("${unreleasedDataDirectory:}") String unreleasedDataDirectory) {
        Assert.notNull(dao, "CollectionsDao cannot be null");
        Assert.notNull(jsonDirPath, "itemJSONDirectory should not be null");
        this.cachingEnabled = cachingEnabled;
        this.jsonDirPath = jsonDirPath;
        // The releases root holds json/ and collections/ side by side.
        this.collectionsDirPath = jsonDirPath.resolveSibling("collections");

        // Resolve the unreleased item JSON directory once at startup. Null means no
        // unreleased directory is configured or it is absent. Not gated on
        // showReleaseStatus: an unreleased item keeps its id in the collection, so
        // its page keeps its breadcrumb and it stays present in the IIIF collection
        // and the homepage count. The flag gates the notice, not the data.
        Path unreleasedPath = null;
        if (!unreleasedDataDirectory.isBlank()) {
            Path candidate = Path.of(unreleasedDataDirectory).resolve("json");
            if (Files.isDirectory(candidate)) {
                unreleasedPath = candidate;
            }
        }
        this.unreleasedItemJSONDirectory = unreleasedPath;

        setCollectionsDao(dao);
    }

    private void setCollectionsDao(CollectionsDao dao) {
        collectionsDao = dao;
        init(false);
    }

    /**
     * Resetting JSON files reads from disk which makes this very slow for large collections
     * so only use if manually called using /refresh url or on startup.
     * @param resetJSONFiles
     */
    public void init(boolean resetJSONFiles) {

        // Build new instances so other threads can keep using the existing
        // collections while a refresh is in progress.
        Map<String, Collection> newCollections = new HashMap<>();
        List<Collection> newRootCollections = new ArrayList<>();
        Set<String> newAllItemIds = new HashSet<>();

        List<String> newSitemapCollectionIds = new ArrayList<>();

        Set<String> newJsonFiles = jsonFiles;
        Set<String> newJsonDirFiles = jsonDirFiles;
        if (newJsonFiles == null || resetJSONFiles) {
            newJsonDirFiles = listJsonFilenames(jsonDirPath);
            newJsonFiles = getJSONFiles(newJsonDirFiles);
        }
        final Set<String> jsonFilesSnapshot = newJsonFiles;
        final Set<String> jsonDirFilesSnapshot = newJsonDirFiles;

        List<String> collectionIds = collectionsDao.getCollectionIds();
        for (String collectionId : collectionIds) {
            Collection collection = collectionsDao.getCollection(collectionId);
            // Check for missing JSON on disk and remove
            collection.getItemIds().removeIf(itemid -> !jsonFilesSnapshot.contains(itemid + ".json"));

            newCollections.put(collectionId, collection);
            newAllItemIds.addAll(collection.getItemIds());
            if (Files.isRegularFile(collectionsDirPath.resolve(collectionId + ".collection.json"))) {
                newSitemapCollectionIds.add(collectionId);
            }
        }
        Collections.sort(newSitemapCollectionIds);

        // Sorted so the sitemap files list items in a stable order.
        List<String> newSitemapItemIds = newAllItemIds.stream()
            .filter(itemid -> jsonDirFilesSnapshot.contains(itemid + ".json"))
            .sorted()
            .collect(Collectors.toUnmodifiableList());

        // Setup the list of root collections used on the homescreen.
        for (Collection c : newCollections.values()) {
            String parentId = c.getParentCollectionId();

            if (parentId == null || parentId.length() == 0) {
                newRootCollections.add(c);
            }

            // set subcollections for each collection
            c.setSubCollections(getSubCollections(c, newCollections));
        }
        Collections.sort(newRootCollections);

        // Atomically publish the new snapshots.
        jsonFiles = newJsonFiles;
        jsonDirFiles = newJsonDirFiles;
        collections = newCollections;
        rootCollections = newRootCollections;
        allItemIds = Collections.unmodifiableSet(newAllItemIds);
        sitemapItemIds = newSitemapItemIds;
        sitemapCollectionIds = Collections.unmodifiableList(newSitemapCollectionIds);

    }

    public synchronized void refreshCollections() {
        if (collectionsDao instanceof CollectionsJSONDao) {
            CollectionsJSONDao jsonDao = (CollectionsJSONDao) collectionsDao;
            jsonDao.refreshData(true);
        }
    }

    public Collection getCollectionFromId(String id) {

        if (!"true".equalsIgnoreCase(cachingEnabled)) {
            Collection collection = collectionsDao.getCollection(id);
            // An id from item JSON may not resolve; the cached branch below returns null
            // for an unknown id rather than throwing, so match it.
            if (collection == null) {
                return null;
            }
            if ("parent".equals(collection.getType())) {
                collection.setSubCollections(getSubCollections(collection));
            }
            pruneItemsWithNoJSON(collection);
            return collection;
        }
        return collections.get(id);

    }

    /**
     * Drops item ids that have no JSON on disk, checking the cached directory listing
     * rather than stat-ing each item individually.
     *
     * <p>With caching disabled this runs on every collection request (page render and
     * each carousel AJAX call), so a per-item {@code File.exists()} costs one syscall
     * per item every time — tens of seconds for Genizah's ~142k items, which is enough
     * to exceed a gateway timeout. The listing is rebuilt by {@link #init(boolean)} at
     * startup and on /refresh, so newly added items appear after the next refresh.
     */
    private void pruneItemsWithNoJSON(Collection collection) {
        final Set<String> snapshot = jsonFiles;
        if (snapshot == null) { return; }
        collection.getItemIds().removeIf(itemid -> !snapshot.contains(itemid + ".json"));
    }

    public List<Collection> getCollections() {

        if (!"true".equalsIgnoreCase(cachingEnabled)) {
            init(false);
        }

        ArrayList<Collection> list = new ArrayList<>(
                collections.values());
        Collections.sort(list);
        return list;

    }

    public List<Collection> getRootCollections() {

        if (!"true".equalsIgnoreCase(cachingEnabled)) {
            init(false);
        }

        return rootCollections;

    }

    public List<Collection> getSubCollections(Collection collection) {

        List<Collection> output = new ArrayList<>();
        for (Collection c : collections.values()) {
            String parentId = c.getParentCollectionId();

            if (parentId != null && parentId.equals(collection.getId())) {
                output.add(c);
            }
        }
        Collections.sort(output);
        return output;
    }

    private List<Collection> getSubCollections(Collection collection, Map<String, Collection> sourceCollections) {

        List<Collection> output = new ArrayList<>();
        for (Collection c : sourceCollections.values()) {
            String parentId = c.getParentCollectionId();

            if (parentId != null && parentId.equals(collection.getId())) {
                output.add(c);
            }
        }
        Collections.sort(output);
        return output;
    }

    public Set<String> getAllItemIds() {
        return allItemIds;
    }

    public List<String> getSitemapItemIds() {
        return sitemapItemIds;
    }

    public List<String> getSitemapCollectionIds() {
        return sitemapCollectionIds;
    }

    /**
     * Careful with this, it can be expensive to build a list of all items on disk.
     * @return
     */
    private Set<String> getJSONFiles(Set<String> mainDirNames) {
        Set<String> names = new HashSet<>(mainDirNames);
        if (unreleasedItemJSONDirectory != null && Files.isDirectory(unreleasedItemJSONDirectory)) {
            names.addAll(listJsonFilenames(unreleasedItemJSONDirectory));
        }
        return names;
    }

    private Set<String> listJsonFilenames(Path dir) {
        final Set<String> names = new HashSet<>();
        try (DirectoryStream<Path> dirstream = Files.newDirectoryStream(Paths.get(String.valueOf(dir)))) {
            for (final Path entry : dirstream) {
                names.add(entry.getFileName().toString());
            }
        } catch (IOException e) {
            e.printStackTrace();
        }
        return names;
    }
}
