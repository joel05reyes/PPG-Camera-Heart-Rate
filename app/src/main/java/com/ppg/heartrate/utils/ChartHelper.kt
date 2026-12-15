package com.ppg.heartrate.utils

import android.content.Context
import android.graphics.Color
import com.github.mikephil.charting.charts.LineChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.components.LimitLine
import com.github.mikephil.charting.data.Entry
import com.github.mikephil.charting.data.LineData
import com.github.mikephil.charting.data.LineDataSet
import com.ppg.heartrate.R

object ChartHelper {

    private val COLOR_R = Color.parseColor("#EF5350")
    private val COLOR_G = Color.parseColor("#66BB6A")
    private val COLOR_B = Color.parseColor("#42A5F5")
    private val COLOR_PEAK = Color.parseColor("#FFA726")
    private val CHART_BG = Color.parseColor("#1A1A24")
    private val TEXT_COLOR = Color.parseColor("#9E9EAA")
    private val GRID_COLOR = Color.parseColor("#2A2A38")

    /** Style a chart with dark theme defaults */
    fun styleChart(chart: LineChart) {
        chart.apply {
            setBackgroundColor(CHART_BG)
            description.isEnabled = false
            setDrawGridBackground(false)
            setTouchEnabled(true)
            isDragEnabled = true
            setScaleEnabled(true)
            setPinchZoom(true)
            setNoDataText("Sin datos")
            setNoDataTextColor(TEXT_COLOR)

            xAxis.apply {
                textColor = TEXT_COLOR
                gridColor = GRID_COLOR
                axisLineColor = GRID_COLOR
                setDrawGridLines(true)
                labelCount = 5
            }
            axisLeft.apply {
                textColor = TEXT_COLOR
                gridColor = GRID_COLOR
                axisLineColor = GRID_COLOR
                setDrawGridLines(true)
            }
            axisRight.isEnabled = false

            legend.apply {
                textColor = TEXT_COLOR
                form = Legend.LegendForm.LINE
                horizontalAlignment = Legend.LegendHorizontalAlignment.CENTER
            }
            animateX(400)
        }
    }

    /** Plot raw R, G, B signals */
    fun plotRawRGB(
        chart: LineChart,
        rawR: FloatArray,
        rawG: FloatArray,
        rawB: FloatArray,
        fps: Float
    ) {
        val rEntries = rawR.mapIndexed { i, v -> Entry(i / fps, v) }
        val gEntries = rawG.mapIndexed { i, v -> Entry(i / fps, v) }
        val bEntries = rawB.mapIndexed { i, v -> Entry(i / fps, v) }

        val dsR = makeDataSet(rEntries, "Canal R", COLOR_R)
        val dsG = makeDataSet(gEntries, "Canal G", COLOR_G)
        val dsB = makeDataSet(bEntries, "Canal B", COLOR_B)

        chart.data = LineData(dsR, dsG, dsB)
        chart.invalidate()
    }

    /** Plot filtered R, G, B signals */
    fun plotFilteredRGB(
        chart: LineChart,
        filtR: FloatArray,
        filtG: FloatArray,
        filtB: FloatArray,
        fps: Float
    ) {
        val rEntries = filtR.mapIndexed { i, v -> Entry(i / fps, v) }
        val gEntries = filtG.mapIndexed { i, v -> Entry(i / fps, v) }
        val bEntries = filtB.mapIndexed { i, v -> Entry(i / fps, v) }

        val dsR = makeDataSet(rEntries, "R filtrado", COLOR_R)
        val dsG = makeDataSet(gEntries, "G filtrado", COLOR_G)
        val dsB = makeDataSet(bEntries, "B filtrado", COLOR_B)

        chart.data = LineData(dsR, dsG, dsB)
        chart.invalidate()
    }

    /**
     * Plot filtered R channel with vertical markers at detected peak positions.
     */
    fun plotRChannelWithPeaks(
        chart: LineChart,
        filtR: FloatArray,
        peakIndices: List<Int>,
        fps: Float
    ) {
        val rEntries = filtR.mapIndexed { i, v -> Entry(i / fps, v) }
        val dsR = makeDataSet(rEntries, "R filtrado", COLOR_R, lineWidth = 2f)

        // Peak markers as scatter entries
        val peakEntries = peakIndices.map { i -> Entry(i / fps, filtR[i]) }
        val dsPeaks = LineDataSet(peakEntries, "Picos R").apply {
            color = COLOR_PEAK
            setCircleColor(COLOR_PEAK)
            circleRadius = 5f
            lineWidth = 0f
            setDrawCircleHole(false)
            setDrawValues(false)
            mode = LineDataSet.Mode.LINEAR
        }

        chart.data = LineData(dsR, dsPeaks)
        chart.invalidate()
    }

    private fun makeDataSet(
        entries: List<Entry>,
        label: String,
        color: Int,
        lineWidth: Float = 1.5f
    ): LineDataSet = LineDataSet(entries, label).apply {
        this.color = color
        this.lineWidth = lineWidth
        setDrawCircles(false)
        setDrawValues(false)
        mode = LineDataSet.Mode.CUBIC_BEZIER
        cubicIntensity = 0.15f
    }
}
