package com.smartwardrobe.local;

import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

final class TaobaoImport {
    private static final Pattern LINK = Pattern.compile("https://[^\\s\\p{IsHan}「」《》<>\"“”]+");
    private static final Pattern NAME = Pattern.compile("「([^」]{1,300})」");
    private static final Pattern SHORT_TARGET = Pattern.compile("\\bvar\\s+url\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern ITEM_ID = Pattern.compile("[0-9]{1,24}");
    private static final int MAX_SHORT_PAGE_BYTES = 256 * 1024;
    private static final int MAX_IMAGE_BYTES = 12 * 1024 * 1024;

    private static final String READ_PAGE = """
        (() => {
            const candidates = [];
            const add = (value, score) => {
                if (!value) return;
                try {
                    const url = new URL(value, document.baseURI);
                    if (url.protocol === 'https:' &&
                        /(^|\\.)alicdn\\.com$/i.test(url.hostname) &&
                        /^\\/(imgextra|bao\\/uploaded)\\//i.test(url.pathname)) {
                        candidates.push({url: url.href, score});
                    }
                } catch (_) {}
            };
            add(document.querySelector('meta[property="og:image"]')?.content, 700);
            for (const image of document.images) {
                const box = image.getBoundingClientRect();
                const visible = box.width >= 140 && box.height >= 140;
                const large = image.naturalWidth >= 300 && image.naturalHeight >= 300;
                if (!visible && !large) continue;
                const position = box.top + scrollY;
                const score = visible && position < 1100 ? 950 - Math.max(0, position) / 4 : 350;
                add(image.currentSrc || image.src, score);
            }
            for (const node of document.querySelectorAll('.js-image-zoom__zoomed-image, [style*="background-image"]')) {
                const box = node.getBoundingClientRect();
                const zoom = node.matches('.js-image-zoom__zoomed-image');
                if (!zoom && (box.width < 140 || box.height < 140)) continue;
                const match = getComputedStyle(node).backgroundImage.match(/^url\\(["']?(.*?)["']?\\)$/);
                if (match) add(match[1], zoom ? 600 : 500);
            }
            candidates.sort((a, b) => b.score - a.score);
            const title = document.querySelector('meta[property="og:title"]')?.content
                || document.querySelector('h1')?.textContent || document.title;
            return {title, urls: [...new Set(candidates.map(x => x.url))].slice(0, 24)};
        })()
        """;

    record Result(String name, Bitmap image) {}
    private record Input(Uri url, String name) {}
    private record Product(String name, List<Uri> images) {}

    private final MainActivity ui;
    private final Consumer<Result> onImport;

    TaobaoImport(MainActivity ui, Consumer<Result> onImport) {
        this.ui = ui;
        this.onImport = onImport;
    }

    private String tr(String text) { return UiLanguage.text(ui, text); }

    void start() {
        Sheet sheet = new Sheet(ui, "网购导入", true);
        sheet.description("粘贴淘宝分享内容或商品链接，导入商品图片。");
        EditText input = ui.field(sheet.content, "商品链接", "", true, false);
        input.setHint(tr("粘贴淘宝分享内容或商品链接"));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMinLines(3);
        input.setMaxLines(6);
        sheet.actionPair("导入链接", () -> {
            Input parsed = parseInput(input.getText().toString());
            if (parsed == null) {
                input.setError(tr("请粘贴淘宝链接或分享内容"));
                input.requestFocus();
                return;
            }
            sheet.dismiss();
            if (isImage(parsed.url)) preview(new Product(parsed.name, List.of(parsed.url)), 0, null);
            else openProduct(parsed);
        }, "取消", sheet::dismiss);
        sheet.show();
    }

    private void openProduct(Input input) {
        if (!isShortLink(input.url)) {
            Uri preferred = preferredProduct(input.url);
            browse(preferred == null ? input : new Input(preferred, input.name));
            return;
        }
        String userAgent;
        try { userAgent = WebSettings.getDefaultUserAgent(ui); }
        catch (RuntimeException unavailable) {
            browse(input);
            return;
        }
        ui.task("解析链接中…", () -> {
            try { return resolveShortLink(input.url, userAgent); }
            catch (IOException failure) { return null; }
        }, direct -> browse(direct == null ? input : new Input(direct, input.name)));
    }

    private static boolean isShortLink(Uri url) {
        String host = url.getHost();
        String path = url.getPath();
        return https(url) && ("e.tb.cn".equalsIgnoreCase(host) || "m.tb.cn".equalsIgnoreCase(host))
                && path != null && path.startsWith("/h.");
    }

    private static Uri preferredProduct(Uri url) {
        String host = url.getHost();
        String path = url.getPath();
        boolean desktop = "item.taobao.com".equalsIgnoreCase(host) && "/item.htm".equals(path);
        boolean legacy = "main.m.taobao.com".equalsIgnoreCase(host) && "/detail/index.html".equals(path);
        if (!https(url) || (!desktop && !legacy)) return null;
        String id = url.getQueryParameter("id");
        return id != null && ITEM_ID.matcher(id).matches()
                ? Uri.parse("https://pages-g.m.taobao.com/wow/z/app/detail-next/item/index").buildUpon()
                        .appendQueryParameter("id", id).appendQueryParameter("x-ssr", "true").build()
                : null;
    }

    private static Uri resolveShortLink(Uri start, String userAgent) throws IOException {
        URL url = new URL(start.toString());
        for (int hop = 0; hop < 4; hop++) {
            Uri address = Uri.parse(url.toString());
            Uri direct = preferredProduct(address);
            if (direct != null || !isShortLink(address)) return direct;
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setRequestProperty("User-Agent", userAgent);
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) return null;
                    url = new URL(url, location);
                    continue;
                }
                if (status != 200) return null;
                String html = new String(readBody(connection, MAX_SHORT_PAGE_BYTES), StandardCharsets.UTF_8);
                Matcher target = SHORT_TARGET.matcher(html);
                return target.find() ? preferredProduct(Uri.parse(target.group(1).replace("&amp;", "&"))) : null;
            } finally { connection.disconnect(); }
        }
        return null;
    }

    private static Input parseInput(String raw) {
        Matcher links = LINK.matcher(raw.replace("\\:", ":").replace("\\/", "/").replace("\\.", ".")
                .replace("\\&", "&").replace("\\_", "_").replace("&amp;", "&"));
        String name = readName(raw);
        while (links.find()) {
            Uri url = Uri.parse(links.group().replaceFirst("[,，。；]+$", ""));
            if (isProduct(url) || isImage(url)) return new Input(url, name);
        }
        return null;
    }

    private static String readName(String raw) {
        Matcher title = NAME.matcher(raw);
        return title.find() ? title.group(1).trim() : "";
    }

    private void imageFallback(String name, Uri productUrl) {
        EditText field = new EditText(ui);
        field.setHint(tr("粘贴商品图片链接"));
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        AlertDialog.Builder panel = new AlertDialog.Builder(ui)
                .setTitle(tr("图片链接导入"))
                .setMessage(tr("在浏览器打开商品主图，复制图片地址后粘贴。")
                        + (name.isEmpty() ? "" : tr("\n商品：") + name))
                .setView(field)
                .setNegativeButton(tr("取消"), null)
                .setPositiveButton(tr("预览图片"), null);
        if (productUrl != null) panel.setNeutralButton(tr("打开商品页"), null);
        AlertDialog dialog = panel.create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                Input parsed = parseInput(field.getText().toString());
                if (parsed == null || !isImage(parsed.url)) {
                    field.setError(tr("请粘贴完整图片链接"));
                    return;
                }
                dialog.dismiss();
                preview(new Product(name, List.of(parsed.url)), 0, null);
            });
            if (productUrl != null) dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                Intent open = new Intent(Intent.ACTION_VIEW, productUrl).addCategory(Intent.CATEGORY_BROWSABLE);
                try { ui.startActivity(open); }
                catch (ActivityNotFoundException failure) {
                    field.setError(tr("请在浏览器打开商品"));
                }
            });
        });
        dialog.show();
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void browse(Input input) {
        Dialog dialog = new Dialog(ui, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout layout = new LinearLayout(ui);
        layout.setOrientation(LinearLayout.VERTICAL);
        LinearLayout toolbar = ui.row();
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setPadding(ui.dp(8), 0, ui.dp(8), 0);
        View close = toolbarIcon(NavIcon.CLOSE, "关闭", dialog::dismiss);
        toolbar.addView(close, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        TextView title = ui.text("网购导入", 16, MainActivity.INK, true);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityHeading(true);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        View more = toolbarIcon(NavIcon.MORE, "更多操作", () -> {});
        toolbar.addView(more, new LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)));
        layout.addView(toolbar, new LinearLayout.LayoutParams(-1, ui.dp(56)));
        ui.rule(layout);
        WebView web;
        try { web = new WebView(ui); }
        catch (RuntimeException failure) {
            new AlertDialog.Builder(ui).setTitle(tr("无法打开淘宝网页"))
                    .setMessage(tr("请在浏览器打开商品，复制图片地址导入。"))
                    .setPositiveButton(tr("用图片地址"), (d, w) -> imageFallback(input.name, input.url)).show();
            return;
        }
        layout.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));
        dialog.setContentView(layout);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setSaveFormData(false);
        web.getSettings().setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return request.isForMainFrame() && !isTaobaoPage(request.getUrl());
            }
        });
        dialog.setOnDismissListener(ignored -> {
            web.stopLoading();
            layout.removeView(web);
            web.destroy();
        });
        Runnable finish = dialog::dismiss;
        more.setOnClickListener(view -> {
            PopupMenu menu = new PopupMenu(ui, more, Gravity.END);
            menu.getMenu().add(tr("选商品图")).setOnMenuItemClickListener(item -> {
                readImages(web, input.name, finish);
                return true;
            });
            menu.getMenu().add(tr("用图片地址")).setOnMenuItemClickListener(item -> {
                dialog.dismiss();
                imageFallback(input.name, input.url);
                return true;
            });
            menu.show();
        });
        web.setOnLongClickListener(view -> {
            WebView.HitTestResult hit = web.getHitTestResult();
            int type = hit.getType();
            Uri url = Uri.parse(hit.getExtra() == null ? "" : hit.getExtra());
            if ((type != WebView.HitTestResult.IMAGE_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE)
                    || !isImage(url) || !canRead(web)) return false;
            if (input.name.isEmpty()) {
                web.evaluateJavascript(READ_PAGE, result -> {
                    if (dialog.isShowing() && canRead(web)) {
                        Product product = product(result, "");
                        preview(new Product(product.name, List.of(url)), 0, finish);
                    }
                });
            } else preview(new Product(input.name, List.of(url)), 0, finish);
            return true;
        });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setLayout(-1, -1);
        web.loadUrl(input.url.toString());
    }

    private View toolbarIcon(int icon, String label, Runnable action) {
        FrameLayout button = new FrameLayout(ui);
        button.setContentDescription(tr(label));
        button.addView(new NavIcon(ui, icon, false, MainActivity.INK),
                new FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER));
        ui.click(button, MainActivity.PAPER, 4, 0, action);
        return button;
    }

    private void readImages(WebView web, String name, Runnable finish) {
        if (!canRead(web)) {
            message("请先打开商品详情", "登录后等待商品图加载。");
            return;
        }
        web.evaluateJavascript(READ_PAGE, result -> {
            if (!web.isAttachedToWindow() || !canRead(web)) return;
            Product product = product(result, name);
            if (product.images.isEmpty()) {
                message("暂无可导入的商品图",
                        "等待主图加载，或长按图片导入。也可使用图片地址。");
            } else preview(product, 0, finish);
        });
    }

    private static boolean canRead(WebView web) {
        String url = web.getUrl();
        return url != null && isProduct(Uri.parse(url));
    }

    private static Product product(String result, String fallbackName) {
        String name = fallbackName;
        LinkedHashMap<String, Uri> images = new LinkedHashMap<>();
        try {
            Object parsed = new JSONTokener(result == null ? "null" : result).nextValue();
            if (parsed instanceof JSONObject page) {
                String title = page.optString("title").replaceFirst("\\s*[-–—|｜]\\s*(手机)?(淘宝|天猫)\\s*$", "").trim();
                if (name.isEmpty() && !title.isEmpty() && !title.matches("淘宝.*|天猫.*|商品详情页?|登录.*")) {
                    name = title.length() > 300 ? title.substring(0, 300) : title;
                }
                JSONArray links = page.optJSONArray("urls");
                if (links != null) {
                    for (int i = 0; i < links.length(); i++) {
                        Uri url = Uri.parse(links.optString(i));
                        if (isImage(url)) {
                            String pathname = url.getPath();
                            String key = pathname.replaceFirst("(?i)(\\.(?:jpg|jpeg|png|webp)).*$", "$1");
                            images.putIfAbsent(key, url);
                        }
                    }
                }
            }
        } catch (org.json.JSONException ignored) {}
        return new Product(name, new ArrayList<>(images.values()));
    }

    private void preview(Product product, int index, Runnable finish) {
        Uri url = product.images.get(index);
        ui.task("下载图片中…", () -> {
            try { return download(url); }
            catch (IOException failure) { return null; }
        }, bitmap -> showPreview(product, index, finish, bitmap));
    }

    private void showPreview(Product product, int index, Runnable finish, Bitmap bitmap) {
        int total = product.images.size();
        AlertDialog dialog = new AlertDialog.Builder(ui).create();
        LinearLayout content = ui.vertical();
        content.setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(16));
        TextView title = ui.editorial(total == 1 ? "商品图片"
                : tr("商品图片") + " " + (index + 1) + " / " + total, 20);
        title.setGravity(Gravity.CENTER);
        title.setAccessibilityHeading(true);
        content.addView(title, new LinearLayout.LayoutParams(-1, -2));
        ui.gap(content, 16);
        if (bitmap == null) {
            content.addView(ui.text("图片读取失败 / 请返回或换一张", 15, MainActivity.MUTED, false));
        } else {
            ImageView image = new ImageView(ui);
            image.setImageBitmap(bitmap);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setContentDescription(tr("商品图片"));
            int imageHeight = Math.min(ui.dp(290), Math.round(ui.getResources().getDisplayMetrics().heightPixels * .45f));
            content.addView(image, new LinearLayout.LayoutParams(-1, imageHeight));
        }
        if (total > 1) {
            LinearLayout navigation = ui.row();
            navigation.setGravity(Gravity.END);
            navigation.addView(ui.ghost("下一张", () -> {
                dialog.dismiss();
                preview(product, (index + 1) % total, finish);
            }));
            content.addView(navigation, new LinearLayout.LayoutParams(-1, -2));
        }
        ui.gap(content, 16);
        LinearLayout actions = ui.row();
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setBaselineAligned(false);
        if (bitmap != null) {
            TextView use = ui.pill("使用此图", true, () -> {
                dialog.dismiss();
                if (finish != null) finish.run();
                onImport.accept(new Result(product.name, bitmap));
            });
            use.setTextSize(16);
            actions.addView(use, new LinearLayout.LayoutParams(0, -2, 1));
            ui.space(actions, 12);
        }
        TextView cancel = ui.ghost("取消", dialog::dismiss);
        cancel.setTextSize(16);
        actions.addView(cancel);
        content.addView(actions, new LinearLayout.LayoutParams(-1, -2));
        dialog.setView(content);
        dialog.show();
    }

    private void message(String title, String detail) {
        new AlertDialog.Builder(ui).setTitle(tr(title)).setMessage(tr(detail))
                .setPositiveButton(tr("知道了"), null).show();
    }

    private static boolean hostIs(String host, String domain) {
        return host != null && (host.equalsIgnoreCase(domain)
                || host.toLowerCase(Locale.ROOT).endsWith("." + domain));
    }

    private static boolean https(Uri url) {
        return "https".equalsIgnoreCase(url.getScheme()) && url.getUserInfo() == null
                && (url.getPort() == -1 || url.getPort() == 443);
    }

    private static boolean isTaobaoPage(Uri url) {
        String host = url.getHost();
        return https(url) && (hostIs(host, "taobao.com") || hostIs(host, "tmall.com")
                || hostIs(host, "tb.cn"));
    }

    private static boolean isProduct(Uri url) {
        String host = url.getHost();
        String path = url.getPath();
        if (!isTaobaoPage(url) || host == null || path == null) return false;
        return host.equalsIgnoreCase("e.tb.cn") || host.equalsIgnoreCase("m.tb.cn")
                || path.equals("/item.htm") || path.equals("/awp/core/detail.htm")
                || path.equals("/detail/detail.html")
                || (host.equalsIgnoreCase("main.m.taobao.com") && path.equals("/detail/index.html"))
                || path.equals("/wow/z/app/detail-next/item/index");
    }

    private static boolean isImage(Uri url) {
        String path = url.getPath();
        return https(url) && hostIs(url.getHost(), "alicdn.com") && path != null
                && (path.startsWith("/imgextra/") || path.startsWith("/bao/uploaded/"));
    }

    private static Bitmap download(Uri start) throws IOException {
        URL url = new URL(start.toString());
        for (int hop = 0; hop < 5; hop++) {
            if (!isImage(Uri.parse(url.toString()))) throw new IOException("Unexpected image URL");
            HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            try {
                int status = connection.getResponseCode();
                if (status >= 300 && status < 400) {
                    String next = connection.getHeaderField("Location");
                    if (next == null) throw new IOException("Missing image redirect");
                    url = new URL(url, next);
                    continue;
                }
                if (status != 200) {
                    throw new IOException("Unexpected image response");
                }
                return decode(readBody(connection, MAX_IMAGE_BYTES));
            } finally { connection.disconnect(); }
        }
        throw new IOException("Too many image redirects");
    }

    private static byte[] readBody(HttpsURLConnection connection, int limit) throws IOException {
        if (connection.getContentLengthLong() > limit) throw new IOException("Response too large");
        try (InputStream in = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (output.size() + count > limit) throw new IOException("Response too large");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static Bitmap decode(byte[] bytes) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (options.outWidth < 1 || options.outHeight < 1) throw new IOException("Invalid image");
        options.inSampleSize = 1;
        while (options.outWidth / options.inSampleSize > 2048
                || options.outHeight / options.inSampleSize > 2048) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (bitmap == null) throw new IOException("Undecodable image");
        return bitmap;
    }
}
