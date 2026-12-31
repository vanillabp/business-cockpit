/**
 * How the Business Cockpit extension and its BPMS halves write into the trail of VanillaBP, the
 * logger <code>io.vanillabp.trail</code>. Everything which is the same for every BPMS is written
 * by the neutral half. A BPMS half adds what only it knows: what its BPMS told it, and what it
 * asked its BPMS.
 */
package io.vanillabp.cockpit.extension.spi.observability;
