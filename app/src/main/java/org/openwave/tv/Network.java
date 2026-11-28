package org.openwave.tv;

import android.content.ContentResolver;
import android.net.Uri;
import java.io.BufferedInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.GZIPInputStream;

public final class Network {
    private Network() { }

    public static InputStream open(String address, ContentResolver resolver) throws Exception {
        if (address.startsWith("content:")) {
            InputStream in = resolver.openInputStream(Uri.parse(address));
            if (in == null) throw new Exception("Could not open selected file");
            return new BufferedInputStream(in);
        }
        URL url = new URL(address);
        if (!url.getProtocol().equals("http") && !url.getProtocol().equals("https"))
            throw new Exception("Only HTTP, HTTPS, and selected local files are supported");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", "OpenWaveTV/0.1");
        connection.setRequestProperty("Accept-Encoding", "gzip");
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            connection.disconnect();
            throw new Exception("Server returned HTTP " + status);
        }
        InputStream in = connection.getInputStream();
        if ("gzip".equalsIgnoreCase(connection.getContentEncoding()) || address.endsWith(".gz"))
            return new GZIPInputStream(in);
        return new BufferedInputStream(in);
    }
}
