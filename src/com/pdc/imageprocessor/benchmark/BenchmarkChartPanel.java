package com.pdc.imageprocessor.benchmark;

import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkMode;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkOperation;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.BenchmarkSuiteResult;
import com.pdc.imageprocessor.benchmark.BenchmarkResult.ModeMetrics;

import javax.swing.JPanel;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.image.BufferedImage;

/**
 * Custom Java2D grouped bar chart panel (no external libraries) for visualizing
 * Execution Time, Speedup, and Efficiency across all operations and modes.
 */
public class BenchmarkChartPanel extends JPanel {

    public enum ChartType {
        EXECUTION_TIME("Execution Time Comparison (Lower is Better)", "Time (ms)"),
        SPEEDUP("Speedup Comparison vs Sequential (Higher is Better)", "Speedup (x)"),
        EFFICIENCY("Parallel & Distributed Efficiency (Higher is Better)", "Efficiency (%)");

        private final String title;
        private final String yAxisLabel;

        ChartType(String title, String yAxisLabel) {
            this.title = title;
            this.yAxisLabel = yAxisLabel;
        }
    }

    private static final Color[] MODE_COLORS = {
            new Color(76, 110, 245),   // Sequential
            new Color(43, 138, 62),    // Parallel 2T
            new Color(12, 133, 153),   // Parallel 4T
            new Color(230, 119, 0),    // Parallel 8T
            new Color(134, 46, 156)    // Distributed 2W
    };

    private final ChartType chartType;
    private BenchmarkSuiteResult suite;

    public BenchmarkChartPanel(ChartType chartType) {
        this.chartType = chartType;
        setBackground(Color.WHITE);
    }

    public void setSuiteResult(BenchmarkSuiteResult suite) {
        this.suite = suite;
        repaint();
    }

    public BufferedImage renderToImage(int width, int height) {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        drawChart(g2, width, height);
        g2.dispose();
        return img;
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        Graphics2D g2 = (Graphics2D) g.create();
        drawChart(g2, getWidth(), getHeight());
        g2.dispose();
    }

    private void drawChart(Graphics2D g2, int width, int height) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        g2.setColor(Color.WHITE);
        g2.fillRect(0, 0, width, height);

        // Title
        g2.setColor(new Color(30, 30, 30));
        g2.setFont(new Font("SansSerif", Font.BOLD, 15));
        FontMetrics titleFm = g2.getFontMetrics();
        int titleX = (width - titleFm.stringWidth(chartType.title)) / 2;
        g2.drawString(chartType.title, titleX, 26);

        if (suite == null) {
            g2.setColor(Color.GRAY);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 13));
            String msg = "Run benchmarks to generate chart.";
            int msgX = (width - g2.getFontMetrics().stringWidth(msg)) / 2;
            g2.drawString(msg, msgX, height / 2);
            return;
        }

        // Legend
        BenchmarkMode[] modes = BenchmarkMode.values();
        g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
        FontMetrics legFm = g2.getFontMetrics();
        int legendWidth = 0;
        for (BenchmarkMode m : modes) {
            legendWidth += 16 + legFm.stringWidth(m.getDisplayName()) + 16;
        }
        int lx = Math.max(20, (width - legendWidth) / 2);
        int ly = 48;
        for (int i = 0; i < modes.length; i++) {
            g2.setColor(MODE_COLORS[i]);
            g2.fillRect(lx, ly - 10, 12, 12);
            g2.setColor(Color.DARK_GRAY);
            g2.drawString(modes[i].getDisplayName(), lx + 16, ly);
            lx += 16 + legFm.stringWidth(modes[i].getDisplayName()) + 16;
        }

        int leftMargin = 72;
        int rightMargin = 24;
        int topMargin = 72;
        int bottomMargin = 52;

        int plotW = width - leftMargin - rightMargin;
        int plotH = height - topMargin - bottomMargin;
        if (plotW <= 40 || plotH <= 40) {
            return;
        }

        // Determine max Y value
        BenchmarkOperation[] ops = BenchmarkOperation.values();
        double maxVal = 0.0;
        for (BenchmarkOperation op : ops) {
            for (BenchmarkMode mode : modes) {
                ModeMetrics m = suite.getMetrics(op, mode);
                if (m.available) {
                    maxVal = Math.max(maxVal, extractValue(m));
                }
            }
        }
        if (chartType == ChartType.SPEEDUP) {
            maxVal = Math.max(maxVal, 1.2);
        } else if (chartType == ChartType.EFFICIENCY) {
            maxVal = Math.max(maxVal, 110.0);
        }
        if (maxVal <= 0.0) {
            maxVal = 1.0;
        }
        maxVal *= 1.15; // Headroom for value labels

        // Gridlines & Y-axis ticks
        int ticks = 5;
        g2.setFont(new Font("SansSerif", Font.PLAIN, 11));
        FontMetrics tickFm = g2.getFontMetrics();
        for (int i = 0; i <= ticks; i++) {
            double val = maxVal * i / ticks;
            int y = topMargin + plotH - (int) Math.round((val / maxVal) * plotH);

            g2.setColor(new Color(230, 230, 230));
            g2.drawLine(leftMargin, y, leftMargin + plotW, y);

            String label = formatAxisValue(val);
            g2.setColor(Color.DARK_GRAY);
            g2.drawString(label, leftMargin - tickFm.stringWidth(label) - 8, y + 4);
        }

        // Y-axis label
        g2.setFont(new Font("SansSerif", Font.BOLD, 11));
        g2.drawString(chartType.yAxisLabel, 12, topMargin - 8);

        // Axes
        g2.setColor(new Color(90, 90, 90));
        g2.drawLine(leftMargin, topMargin, leftMargin, topMargin + plotH);
        g2.drawLine(leftMargin, topMargin + plotH, leftMargin + plotW, topMargin + plotH);

        // Reference line (1.0x for Speedup, 100% for Efficiency)
        if (chartType == ChartType.SPEEDUP || chartType == ChartType.EFFICIENCY) {
            double refVal = (chartType == ChartType.SPEEDUP) ? 1.0 : 100.0;
            if (refVal <= maxVal) {
                int refY = topMargin + plotH - (int) Math.round((refVal / maxVal) * plotH);
                Stroke oldStroke = g2.getStroke();
                g2.setStroke(new BasicStroke(1.2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_BEVEL,
                        0, new float[]{5f, 4f}, 0));
                g2.setColor(new Color(180, 50, 50));
                g2.drawLine(leftMargin, refY, leftMargin + plotW, refY);
                g2.setStroke(oldStroke);
            }
        }

        // Grouped bars
        int groupCount = ops.length;
        int groupWidth = plotW / groupCount;
        int barSpacing = 4;
        int usableGroupW = Math.max(30, (int) (groupWidth * 0.78));
        int barWidth = Math.max(8, (usableGroupW - barSpacing * (modes.length - 1)) / modes.length);

        g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
        FontMetrics barFm = g2.getFontMetrics();

        for (int gIdx = 0; gIdx < groupCount; gIdx++) {
            BenchmarkOperation op = ops[gIdx];
            int totalBarsW = modes.length * barWidth + (modes.length - 1) * barSpacing;
            int groupStartX = leftMargin + gIdx * groupWidth + (groupWidth - totalBarsW) / 2;

            for (int mIdx = 0; mIdx < modes.length; mIdx++) {
                ModeMetrics m = suite.getMetrics(op, modes[mIdx]);
                int bx = groupStartX + mIdx * (barWidth + barSpacing);

                if (!m.available) {
                    g2.setColor(Color.GRAY);
                    String na = "N/A";
                    g2.drawString(na, bx + (barWidth - barFm.stringWidth(na)) / 2, topMargin + plotH - 4);
                    continue;
                }

                double val = extractValue(m);
                int barH = Math.max(1, (int) Math.round((val / maxVal) * plotH));
                int by = topMargin + plotH - barH;

                g2.setColor(MODE_COLORS[mIdx]);
                g2.fillRect(bx, by, barWidth, barH);
                g2.setColor(MODE_COLORS[mIdx].darker());
                g2.drawRect(bx, by, barWidth, barH);

                String valText = formatBarValue(val);
                int tx = bx + (barWidth - barFm.stringWidth(valText)) / 2;
                int ty = Math.max(topMargin + 10, by - 4);
                g2.setColor(new Color(40, 40, 40));
                g2.drawString(valText, tx, ty);
            }

            // X-axis group label
            g2.setFont(new Font("SansSerif", Font.BOLD, 11));
            FontMetrics opFm = g2.getFontMetrics();
            String opLabel = op.getDisplayName();
            int opX = leftMargin + gIdx * groupWidth + (groupWidth - opFm.stringWidth(opLabel)) / 2;
            g2.setColor(Color.DARK_GRAY);
            g2.drawString(opLabel, opX, topMargin + plotH + 22);
            g2.setFont(new Font("SansSerif", Font.PLAIN, 10));
        }
    }

    private double extractValue(ModeMetrics m) {
        return switch (chartType) {
            case EXECUTION_TIME -> m.avgMs;
            case SPEEDUP -> m.speedup;
            case EFFICIENCY -> m.efficiencyPct;
        };
    }

    private String formatAxisValue(double val) {
        if (chartType == ChartType.EXECUTION_TIME) {
            return val >= 100 ? String.format("%.0f", val) : String.format("%.1f", val);
        } else if (chartType == ChartType.SPEEDUP) {
            return String.format("%.2fx", val);
        } else {
            return String.format("%.0f%%", val);
        }
    }

    private String formatBarValue(double val) {
        if (chartType == ChartType.EXECUTION_TIME) {
            return val >= 100 ? String.format("%.0f", val) : String.format("%.1f", val);
        } else if (chartType == ChartType.SPEEDUP) {
            return String.format("%.2f", val);
        } else {
            return String.format("%.0f%%", val);
        }
    }
}
