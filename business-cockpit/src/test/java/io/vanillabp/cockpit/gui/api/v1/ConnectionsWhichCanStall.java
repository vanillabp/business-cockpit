package io.vanillabp.cockpit.gui.api.v1;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

import org.springframework.mock.web.DelegatingServletOutputStream;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/** The connections of a test, each of which can behave as if its browser stopped reading. */
class ConnectionsWhichCanStall implements Filter {

  private final Map<ServletResponse, Semaphore> stalledBrowsers = new ConcurrentHashMap<>();

  /** From now on every write to this browser waits until the permits are there. */
  Semaphore stall(
      final ServletResponse browser) {

    final var permits = new Semaphore(0);
    stalledBrowsers.put(browser, permits);
    return permits;

  }

  @Override
  public void doFilter(
      final ServletRequest request,
      final ServletResponse response,
      final FilterChain chain) throws IOException, ServletException {

    chain.doFilter(request, new HttpServletResponseWrapper((HttpServletResponse) response) {

      @Override
      public ServletOutputStream getOutputStream() throws IOException {

        final var connection = super.getOutputStream();
        return new DelegatingServletOutputStream(new FilterOutputStream(connection) {

          @Override
          public void write(
              final byte[] bytes,
              final int from,
              final int length) throws IOException {
            waitWhileStalled();
            out.write(bytes, from, length);
          }

          @Override
          public void write(
              final int oneByte) throws IOException {
            waitWhileStalled();
            out.write(oneByte);
          }

          private void waitWhileStalled() {
            final var permits = stalledBrowsers.get(getResponse());
            if (permits != null) {
              permits.acquireUninterruptibly();
            }
          }

        });

      }

    });

  }

}
