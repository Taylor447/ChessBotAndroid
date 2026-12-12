package com.nduct.chessbot

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter

class StockfishEngine(private val context: Context) {

    data class EngineResult(
        val bestMove: String?,
        val secondMove: String? = null,
        val evalText: String = "",
        val depth: Int = 0,
        val scoreGapCp: Int? = null
    )

    private var process: Process? = null
    private var reader: BufferedReader? = null
    private var writer: BufferedWriter? = null
    private var currentElo = 3200
    private var currentMultiPv = 1

    @Synchronized
    fun start(
        elo: Int = 3200,
        multiPv: Int = 1,
        threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 6),
        hashMb: Int = 192
    ) {
        if (process != null && process!!.isAlive) {
            updateOptions(elo, multiPv)
            return
        }
        val bin = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        if (!bin.exists()) {
            throw IllegalStateException("Không tìm thấy libstockfish.so tại ${bin.absolutePath}")
        }
        val pb = ProcessBuilder(bin.absolutePath)
        pb.redirectErrorStream(true)
        process = pb.start()
        reader = BufferedReader(InputStreamReader(process!!.inputStream))
        writer = BufferedWriter(OutputStreamWriter(process!!.outputStream))

        sendCommand("uci")
        waitFor("uciok")
        sendCommand("setoption name Threads value $threads")
        sendCommand("setoption name Hash value $hashMb")
        sendCommand("setoption name Move Overhead value 30")
        updateOptions(elo, multiPv)
    }

    @Synchronized
    fun updateOptions(elo: Int, multiPv: Int) {
        if (process == null || !process!!.isAlive) return
        currentElo = elo
        currentMultiPv = multiPv.coerceIn(1, 2)
        sendCommand("setoption name MultiPV value $currentMultiPv")
        sendCommand("setoption name Skill Level value 20")
        if (elo < 3200) {
            val clamped = elo.coerceIn(1320, 3190)
            sendCommand("setoption name UCI_LimitStrength value true")
            sendCommand("setoption name UCI_Elo value $clamped")
        } else {
            sendCommand("setoption name UCI_LimitStrength value false")
        }
        sendCommand("isready")
        waitFor("readyok")
    }

    @Synchronized
    fun getBestMove(fen: String, movetimeMs: Int = 1000, multiPv: Int = 1): EngineResult {
        if (process == null || !process!!.isAlive) {
            start(elo = currentElo, multiPv = multiPv)
        } else if (multiPv != currentMultiPv) {
            updateOptions(currentElo, multiPv)
        }

        sendCommand("position fen $fen")
        sendCommand("go movetime $movetimeMs")

        var evalText = ""
        var bestDepth = 0
        var pv1Move: String? = null
        var pv2Move: String? = null
        var pv1ScoreCp: Int? = null
        var pv2ScoreCp: Int? = null
        var pv1ScoreDepth = -1
        var pv2ScoreDepth = -1

        while (true) {
            val line = reader?.readLine() ?: return EngineResult(null, null, evalText, bestDepth)
            if (line.startsWith("info ") && line.contains(" pv ")) {
                val tokens = line.split(" ")
                val depthIdx = tokens.indexOf("depth")
                val d = if (depthIdx != -1) tokens.getOrNull(depthIdx + 1)?.toIntOrNull() ?: 0 else 0

                val multipvIdx = tokens.indexOf("multipv")
                val pvNum = if (multipvIdx != -1) tokens.getOrNull(multipvIdx + 1)?.toIntOrNull() ?: 1 else 1

                val pvIdx = tokens.indexOf(" pv ")
                val firstPvMove = if (pvIdx != -1) tokens.getOrNull(pvIdx + 1) else {
                    val rawIdx = tokens.indexOf("pv")
                    if (rawIdx != -1) tokens.getOrNull(rawIdx + 1) else null
                }

                if (pvNum == 1) {
                    if (d >= bestDepth) bestDepth = d
                    if (firstPvMove != null) pv1Move = firstPvMove
                } else if (pvNum == 2 && firstPvMove != null) {
                    pv2Move = firstPvMove
                }

                val scoreIdx = tokens.indexOf("score")
                if (scoreIdx != -1 && scoreIdx + 2 < tokens.size) {
                    val type = tokens[scoreIdx + 1]
                    val valInt = tokens[scoreIdx + 2].toIntOrNull()
                    if (valInt != null) {
                        if (pvNum == 1) {
                            evalText = if (type == "mate") {
                                "M$valInt"
                            } else {
                                val pawns = valInt / 100.0
                                if (pawns >= 0) String.format("+%.2f", pawns) else String.format("%.2f", pawns)
                            }
                        }
                        if (type == "cp") {
                            if (pvNum == 1 && d >= pv1ScoreDepth) {
                                pv1ScoreCp = valInt
                                pv1ScoreDepth = d
                            } else if (pvNum == 2 && d >= pv2ScoreDepth) {
                                pv2ScoreCp = valInt
                                pv2ScoreDepth = d
                            }
                        }
                    }
                }
            }

            if (line.startsWith("bestmove ")) {
                val parts = line.split(" ")
                val move = parts.getOrNull(1)
                val finalBest = if (move == "(none)") null else move
                return EngineResult(
                    bestMove = finalBest ?: pv1Move,
                    secondMove = if (pv2Move != finalBest) pv2Move else null,
                    evalText = evalText,
                    depth = bestDepth,
                    scoreGapCp = if (pv1ScoreCp != null && pv2ScoreCp != null &&
                        pv1ScoreDepth == pv2ScoreDepth
                    ) (pv1ScoreCp - pv2ScoreCp).coerceAtLeast(0) else null
                )
            }
        }
    }

    private fun sendCommand(cmd: String) {
        writer?.apply {
            write(cmd)
            newLine()
            flush()
        }
    }

    private fun waitFor(token: String) {
        while (true) {
            val line = reader?.readLine() ?: break
            if (line.contains(token)) break
        }
    }

    @Synchronized
    fun stop() {
        try {
            sendCommand("quit")
        } catch (_: Exception) {
        }
        process?.destroy()
        process = null
        reader = null
        writer = null
    }
}
