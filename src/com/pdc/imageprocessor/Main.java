package com.pdc.imageprocessor;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Entry point for the Parallel & Distributed Image Processing System (Phase 1).
 * Launches the Swing GUI on the Event Dispatch Thread (EDT).
 */
public class Main {

    public static void main(String[] args) {
        // Use the operating system's native look and feel for a cleaner appearance
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {
            // Fall back to default Java Swing look and feel if native fails
        }

        // Always start Swing GUIs on the Event Dispatch Thread
        SwingUtilities.invokeLater(() -> {
            ImageProcessorFrame frame = new ImageProcessorFrame();
            frame.setVisible(true);
        });
    }
}
