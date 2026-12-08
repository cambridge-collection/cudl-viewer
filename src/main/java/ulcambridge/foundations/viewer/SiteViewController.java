package ulcambridge.foundations.viewer;


import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Controller;
import org.springframework.util.Assert;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.UriComponentsBuilder;
import ulcambridge.foundations.viewer.utils.RefreshCache;
import ulcambridge.foundations.viewer.model.Collection;
import ulcambridge.foundations.viewer.model.Properties;
import ulcambridge.foundations.viewer.utils.MiradorUtils;

import javax.servlet.RequestDispatcher;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Paths;
import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

@Controller
public class SiteViewController {

    private static final DateTimeFormatter REFRESH_STATUS_TIME_FORMATTER =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneId.systemDefault());

    private final CollectionFactory collectionFactory;
    private static final ModelAndView FOUR_OH_FOUR_MAV = new ModelAndView("jsp/errors/404");
    private final String contentHtmlUrl;
    private final RefreshCache cacheRefresher;
    private final URI rootURL;

    private static final String SITEMAP_NS = "http://www.sitemaps.org/schemas/sitemap/0.9";
    // Well under the protocol's 50,000 URL / 50MB per-file limits.
    static final int SITEMAP_ITEMS_PER_FILE = 10_000;
    private static final List<String> SITEMAP_STATIC_PATHS = List.of(
        "/", "/about/", "/about-dl-platform", "/news/", "/help/", "/terms/", "/contributors/",
        "/collections/");
    // Prefix matches, so /search also covers /search/JSON, /search/JSONAdvanced etc.
    private static final List<String> ROBOTS_DISALLOWED_PATHS = List.of(
        "/search", "/ui/", "/img/", "/images/", "/themeui/", "/mirador-ui/", "/document-views/",
        "/models/", "/embed/");

    @Autowired
    public SiteViewController(CollectionFactory collectionFactory,
                              @Value("${cudl-viewer-content.html.path}") String contentHtmlPath,
                              RefreshCache cacheRefresher,
                              @Qualifier("rootUrl") URI rootUrl) {
        Assert.notNull(collectionFactory);
        Assert.notNull(contentHtmlPath, "cudl-viewer-content.html.path is required");
        Assert.notNull(rootUrl, "rootUrl is required");

        this.collectionFactory = collectionFactory;
        this.contentHtmlUrl = Paths.get(contentHtmlPath).toUri().toString();
        this.cacheRefresher = cacheRefresher;
        this.rootURL = rootUrl;
    }

    // on path /
    @RequestMapping(value = "/")
    public ModelAndView handleRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/index");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);

        modelAndView.addObject("downtimeWarning",
                Properties.getString("downtimeWarning"));

        DecimalFormat formatter = new DecimalFormat("###,###,###");

        modelAndView
                .addObject("itemCount", formatter.format(this.collectionFactory
                                .getAllItemIds().size()));

        List<Collection> rootCollections = this.collectionFactory
                .getRootCollections();
        // Collections.shuffle(allCollections); // shuffle to randomise
        // collection order.
        modelAndView.addObject("rootCollections", rootCollections);

        return modelAndView;
    }

    // on path /news/
    @RequestMapping(value = "/news")
    public ModelAndView handleNewsRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/news");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /about/
    @RequestMapping(value = "/about")
    public ModelAndView handleAboutRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/about");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /dl-platform/
    @RequestMapping(value = "/about-dl-platform")
    public ModelAndView handleDLPlatformRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/about-dl-platform");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /help/
    @RequestMapping(value = "/help")
    public ModelAndView handleHelpRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/help");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /mirador/
    @RequestMapping(value = "/mirador/{id}/{pagenum}")
    public ModelAndView handleMiradorRequest(@PathVariable("id") String id,
            @PathVariable("pagenum") int pagenum, HttpServletRequest request,
                                    @Value("${rootURL}") String baseURL) {

        // Show page 1 if anything below 1 is requested.
        if (pagenum<1) { pagenum=1; }

        String manifestId = baseURL+"/iiif/"+id;
        String canvasId = manifestId + "/canvas/" +pagenum;

        MiradorUtils miradorUtils = new MiradorUtils(id, manifestId, canvasId);

        ModelAndView modelAndView = new ModelAndView("jsp/mirador");
        modelAndView.addObject("id", id);
        modelAndView.addObject("pagenum", pagenum);
        modelAndView.addObject("baseURL", baseURL);
        modelAndView.addObject("miradorUtils", miradorUtils);
        return modelAndView;
    }

    // Enable from properties. Should only be enabled on staging / dev
    @RequestMapping(value = "/refresh", method = RequestMethod.GET,
        produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public String handleRefreshRequest(@Value("${enable.refresh:false}") String enableRefresh) {

        if ("true".equals(enableRefresh)) {
            if (this.cacheRefresher.isRefreshInProgress()) {
                return "{ \"refresh_started\":false, \"refresh_in_progress\":true }";
            }

            this.cacheRefresher.refreshAllAsync();

            return "{ \"refresh_started\":true, \"refresh_in_progress\":true }";
        } else {
            return "{ \"refresh_started\":false, \"refresh_in_progress\":false }";
        }
    }

    @RequestMapping(value = "/refresh/status", method = RequestMethod.GET,
        produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    public Map<String, Object> handleRefreshStatusRequest(@Value("${enable.refresh:false}") String enableRefresh) {

        boolean enabled = "true".equals(enableRefresh);

        Map<String, Object> status = new HashMap<>();
        status.put("enabled", enabled);
        status.put("refresh_in_progress", enabled && this.cacheRefresher.isRefreshInProgress());
        long lastStarted = this.cacheRefresher.getLastRefreshStartTime();
        long lastCompleted = this.cacheRefresher.getLastRefreshEndTime();
        status.put("last_started", lastStarted);
        status.put("last_completed", lastCompleted);
        status.put("last_started_iso", formatMillisAsIso(lastStarted));
        status.put("last_completed_iso", formatMillisAsIso(lastCompleted));
        status.put("last_successful", this.cacheRefresher.isLastRefreshSuccessful());

        return status;
    }

    private String formatMillisAsIso(long millis) {
        if (millis <= 0L) {
            return null;
        }
        return REFRESH_STATUS_TIME_FORMATTER.format(Instant.ofEpochMilli(millis));
    }

    // on path /terms/
    @RequestMapping(value = "/terms")
    public ModelAndView handleTermsRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/terms");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /contributors/
    @RequestMapping(value = "/contributors")
    public ModelAndView handleContributorsRequest() {

        ModelAndView modelAndView = new ModelAndView("jsp/contributors");
        modelAndView.addObject("contentHTMLURL", contentHtmlUrl);
        return modelAndView;
    }

    // on path /errors/404.html
    @RequestMapping(value = "/errors/404.html")
    public ModelAndView handle404() {
        return FOUR_OH_FOUR_MAV;
    }

    private String formatThrowable(Throwable t) {
        StringWriter writer = new StringWriter();
        t.printStackTrace(new PrintWriter(writer));
        return writer.toString();
    }

    private Throwable getErrorException(HttpServletRequest request) {
        Object exc = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);

        if(exc == null)
            return null;

        // Should always be the case
        assert exc instanceof Throwable;
        return (Throwable)exc;
    }

    // on path /errors/500.html
    @RequestMapping(value = "/errors/500.html")
    public ModelAndView handle500(HttpServletRequest request) {

        ModelAndView mv = new ModelAndView("jsp/errors/500");

        Throwable t = this.getErrorException(request);
        if(t != null) {
            mv.addObject("exception", t);
        }

        return mv;
    }

    // on path /robots.txt
    @RequestMapping(value = "/robots.txt")
    public ModelAndView handleRobots(HttpServletResponse response)
            throws IOException {

        response.setContentType("text/plain");
        PrintWriter out = response.getWriter();
        out.println("User-agent: *");
        for (String path : ROBOTS_DISALLOWED_PATHS) {
            out.println("Disallow: " + path);
        }
        out.println();
        out.println("Sitemap: " + absoluteUrl("/sitemap.xml"));
        out.close();
        return null;
    }

    // on path /sitemap.xml
    @RequestMapping(value = "/sitemap.xml")
    public void handleSitemapIndex(HttpServletResponse response)
            throws IOException, XMLStreamException {

        int itemFiles = (collectionFactory.getSitemapItemIds().size() + SITEMAP_ITEMS_PER_FILE - 1)
            / SITEMAP_ITEMS_PER_FILE;

        XMLStreamWriter xml = startSitemap(response, "sitemapindex");
        writeSitemapEntry(xml, "sitemap", absoluteUrl("/sitemap-pages.xml"));
        for (int i = 1; i <= itemFiles; i++) {
            writeSitemapEntry(xml, "sitemap", absoluteUrl("/sitemap-items-" + i + ".xml"));
        }
        endSitemap(xml);
    }

    @RequestMapping(value = "/sitemap-pages.xml")
    public void handleSitemapPages(HttpServletResponse response)
            throws IOException, XMLStreamException {

        XMLStreamWriter xml = startSitemap(response, "urlset");
        for (String path : SITEMAP_STATIC_PATHS) {
            writeSitemapEntry(xml, "url", absoluteUrl(path));
        }
        for (String collectionId : collectionFactory.getSitemapCollectionIds()) {
            writeSitemapEntry(xml, "url", absoluteUrl("/collections/{id}", collectionId));
        }
        endSitemap(xml);
    }

    @RequestMapping(value = "/sitemap-items-{fileNumber}.xml")
    public void handleSitemapItems(@PathVariable("fileNumber") int fileNumber,
                                   HttpServletResponse response)
            throws IOException, XMLStreamException {

        List<String> itemIds = collectionFactory.getSitemapItemIds();
        long from = (fileNumber - 1L) * SITEMAP_ITEMS_PER_FILE;
        if (fileNumber < 1 || from >= itemIds.size()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        int to = (int) Math.min(from + SITEMAP_ITEMS_PER_FILE, itemIds.size());

        XMLStreamWriter xml = startSitemap(response, "urlset");
        for (String itemId : itemIds.subList((int) from, to)) {
            writeSitemapEntry(xml, "url", absoluteUrl("/view/{id}", itemId));
        }
        endSitemap(xml);
    }

    private String absoluteUrl(String path, Object... uriVariables) {
        return UriComponentsBuilder.fromUri(rootURL)
            .path(path)
            .build()
            .expand(uriVariables)
            .encode()
            .toUriString();
    }

    private XMLStreamWriter startSitemap(HttpServletResponse response, String rootElement)
            throws IOException, XMLStreamException {

        response.setContentType("application/xml;charset=UTF-8");
        XMLStreamWriter xml = XMLOutputFactory.newInstance()
            .createXMLStreamWriter(response.getOutputStream(), "UTF-8");
        xml.writeStartDocument("UTF-8", "1.0");
        xml.writeStartElement(rootElement);
        xml.writeDefaultNamespace(SITEMAP_NS);
        return xml;
    }

    private void writeSitemapEntry(XMLStreamWriter xml, String element, String loc)
            throws XMLStreamException {

        xml.writeStartElement(element);
        xml.writeStartElement("loc");
        xml.writeCharacters(loc);
        xml.writeEndElement();
        xml.writeEndElement();
    }

    private void endSitemap(XMLStreamWriter xml) throws XMLStreamException {
        xml.writeEndElement();
        xml.writeEndDocument();
        xml.flush();
        xml.close();
    }
}
