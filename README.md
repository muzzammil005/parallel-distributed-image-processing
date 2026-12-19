# Parallel and Distributed Image Processing System with Performance Benchmarking

A Java Swing application built with standard JDK libraries (no external dependencies) demonstrating sequential, multithreaded (`ExecutorService`), and socket-based distributed (`ServerSocket` / `Socket`) image processing with live performance benchmarking and Java2D visualization.

## Features (Phases 1–5)
- **GUI & Image Filters:** Upload JPG/PNG images, view Original vs. Processed side by side, and apply Grayscale, Brightness (`±25`), 3×3 Box Blur, Sobel Edge Detection, and Reset.
- **Parallel Processing (`ParallelProcessor`):** Horizontal strip partitioning with `Executors.newFixedThreadPool(threads)` (2, 4, 8 threads) and 1-pixel halo reads for neighborhood filters.
- **Distributed Processing (`WorkerServer` & `MasterClient`):** Master–worker TCP binary protocol (`DataInputStream` / `DataOutputStream`) across two local worker processes (`localhost:5001` and `localhost:5002`).
- **Benchmarking & Visualization (`BenchmarkRunner`, `BenchmarkChartPanel`, `BenchmarkDialog`):** 1 warm-up + 5 measured trials (`System.nanoTime()`), pixel-equivalence verification, comparison `JTable`, custom Java2D bar charts (Execution Time, Speedup, Efficiency), CSV export, and PNG chart export.

## Project Structure
```text
src/
└── com/pdc/imageprocessor/
    ├── Main.java
    ├── ImageProcessor.java
    ├── ParallelProcessor.java
    ├── ImageProcessorFrame.java
    ├── distributed/
    │   ├── DistributedProtocol.java
    │   ├── WorkerServer.java
    │   └── MasterClient.java
    └── benchmark/
        ├── BenchmarkResult.java
        ├── BenchmarkRunner.java
        ├── BenchmarkChartPanel.java
        └── BenchmarkDialog.java
```

## Compile & Run (Windows PowerShell)

**Compile all packages:**
```powershell
mkdir bin -Force
javac -d bin src\com\pdc\imageprocessor\*.java src\com\pdc\imageprocessor\distributed\*.java src\com\pdc\imageprocessor\benchmark\*.java
```

**Run Distributed Workers (optional, for Phase 4 & 5 Distributed mode):**
```powershell
# Terminal 1
java -cp bin com.pdc.imageprocessor.distributed.WorkerServer 5001

# Terminal 2
java -cp bin com.pdc.imageprocessor.distributed.WorkerServer 5002
```

**Run Main Application:**
```powershell
# Terminal 3
java -cp bin com.pdc.imageprocessor.Main
```
