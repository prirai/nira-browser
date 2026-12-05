package com.prirai.android.nira.game

import android.content.Context
import kotlin.random.Random

/** 2048 rules plus persistence; the board, score and best score live in SharedPreferences. */
class Game2048(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nira_2048", Context.MODE_PRIVATE)

    /** Tiles on the board plus the ones just merged away (dying), kept one move so they can slide into place. */
    data class Tile(
        val id: Int,
        val row: Int,
        val col: Int,
        val value: Int,
        val fresh: Boolean = false,
        val merged: Boolean = false,
        val dying: Boolean = false,
    )

    var tiles: List<Tile> = emptyList()
        private set
    private var nextId = 0
    private val cells: IntArray
        get() = IntArray(SIZE * SIZE).also { grid -> tiles.filter { !it.dying }.forEach { grid[it.row * SIZE + it.col] = it.value } }
    var score = 0
        private set
    var best = prefs.getInt(KEY_BEST, 0)
        private set
    var won = false
        private set
    var over = false
        private set
    private var keepPlaying = false
    val showWin get() = won && !keepPlaying

    init {
        val saved = prefs.getString(KEY_CELLS, null)?.split(',')?.mapNotNull { it.toIntOrNull() }
        if (saved != null && saved.size == SIZE * SIZE) {
            tiles = saved.mapIndexedNotNull { i, v -> if (v == 0) null else Tile(nextId++, i / SIZE, i % SIZE, v) }
            score = prefs.getInt(KEY_SCORE, 0)
            won = prefs.getBoolean(KEY_WON, false)
            keepPlaying = prefs.getBoolean(KEY_KEEP, false)
            over = !canMove()
        } else {
            restart()
        }
    }

    fun restart() {
        tiles = emptyList()
        score = 0
        won = false
        over = false
        keepPlaying = false
        spawn()
        spawn()
        save()
    }

    fun keepPlaying() {
        keepPlaying = true
        save()
    }

    /** Slides toward [dir]; returns whether anything moved. */
    fun move(dir: Direction): Boolean {
        if (over || showWin) return false
        val live = tiles.filter { !it.dying }
        val next = ArrayList<Tile>()
        var gained = 0
        var moved = false
        for (line in 0 until SIZE) {
            val inLine = live.filter { lineOf(dir, it) == line }.sortedBy { orderOf(dir, it) }
            var k = 0
            var i = 0
            while (i < inLine.size) {
                val a = inLine[i]
                val b = inLine.getOrNull(i + 1)
                val (r, c) = position(dir, line, k)
                if (b != null && a.value == b.value) {
                    next += a.copy(row = r, col = c, value = a.value * 2, merged = true, fresh = false)
                    next += b.copy(row = r, col = c, fresh = false, merged = false, dying = true)
                    gained += a.value * 2
                    moved = true
                    i += 2
                } else {
                    if (a.row != r || a.col != c) moved = true
                    next += a.copy(row = r, col = c, fresh = false, merged = false)
                    i++
                }
                k++
            }
        }
        if (!moved) return false
        tiles = next
        score += gained
        if (score > best) best = score
        if (tiles.any { !it.dying && it.value >= 2048 }) won = true
        spawn()
        over = !canMove()
        save()
        return true
    }

    private fun lineOf(dir: Direction, t: Tile) = if (dir == Direction.Left || dir == Direction.Right) t.row else t.col

    // Position along the line, nearest the side tiles slide toward first.
    private fun orderOf(dir: Direction, t: Tile) = when (dir) {
        Direction.Left -> t.col
        Direction.Right -> -t.col
        Direction.Up -> t.row
        Direction.Down -> -t.row
    }

    private fun position(dir: Direction, line: Int, k: Int) = when (dir) {
        Direction.Left -> line to k
        Direction.Right -> line to SIZE - 1 - k
        Direction.Up -> k to line
        Direction.Down -> SIZE - 1 - k to line
    }

    private fun spawn() {
        val grid = cells
        val empty = grid.indices.filter { grid[it] == 0 }
        if (empty.isEmpty()) return
        val at = empty.random()
        tiles = tiles + Tile(nextId++, at / SIZE, at % SIZE, if (Random.nextInt(10) == 0) 4 else 2, fresh = true)
    }

    private fun canMove(): Boolean {
        val grid = cells
        if (grid.any { it == 0 }) return true
        for (r in 0 until SIZE) for (c in 0 until SIZE) {
            val v = grid[r * SIZE + c]
            if (c + 1 < SIZE && grid[r * SIZE + c + 1] == v) return true
            if (r + 1 < SIZE && grid[(r + 1) * SIZE + c] == v) return true
        }
        return false
    }

    private fun save() {
        prefs.edit()
            .putString(KEY_CELLS, cells.joinToString(","))
            .putInt(KEY_SCORE, score)
            .putInt(KEY_BEST, best)
            .putBoolean(KEY_WON, won)
            .putBoolean(KEY_KEEP, keepPlaying)
            .apply()
    }

    enum class Direction { Left, Right, Up, Down }

    companion object {
        const val SIZE = 4
        private const val KEY_CELLS = "cells"
        private const val KEY_SCORE = "score"
        private const val KEY_BEST = "best"
        private const val KEY_WON = "won"
        private const val KEY_KEEP = "keep"
    }
}
