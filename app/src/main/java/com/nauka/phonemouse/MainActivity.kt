package com.nauka.phonemouse

import android.Manifest
import android.bluetooth.*
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

class MainActivity : AppCompatActivity(), SensorEventListener {

    // ---------- 마우스 HID 리포트 서술자(3버튼 상대좌표 마우스) ----------
    // 리포트 형식: [버튼(1바이트)] [dx] [dy] [휠]  = 총 4바이트
    private val mouseDescriptor = byteArrayOf(
        0x05, 0x01,        // Usage Page (Generic Desktop)
        0x09, 0x02,        // Usage (Mouse)
        0xA1.toByte(), 0x01,  // Collection (Application)
        0x09, 0x01,        //   Usage (Pointer)
        0xA1.toByte(), 0x00,  //   Collection (Physical)
        0x05, 0x09,        //     Usage Page (Buttons)
        0x19, 0x01,        //     Usage Minimum (1)
        0x29, 0x03,        //     Usage Maximum (3)
        0x15, 0x00,        //     Logical Minimum (0)
        0x25, 0x01,        //     Logical Maximum (1)
        0x95.toByte(), 0x03,  //     Report Count (3)
        0x75, 0x01,        //     Report Size (1)
        0x81.toByte(), 0x02,  //     Input (Data,Var,Abs) - 버튼 3개
        0x95.toByte(), 0x01,  //     Report Count (1)
        0x75, 0x05,        //     Report Size (5)
        0x81.toByte(), 0x03,  //     Input (Const) - 패딩
        0x05, 0x01,        //     Usage Page (Generic Desktop)
        0x09, 0x30,        //     Usage (X)
        0x09, 0x31,        //     Usage (Y)
        0x09, 0x38,        //     Usage (Wheel)
        0x15, 0x81.toByte(),  //     Logical Minimum (-127)
        0x25, 0x7F,        //     Logical Maximum (127)
        0x75, 0x08,        //     Report Size (8)
        0x95.toByte(), 0x03,  //     Report Count (3)
        0x81.toByte(), 0x06,  //     Input (Data,Var,Rel) - X,Y,휠
        0xC0.toByte(),     //   End Collection
        0xC0.toByte()      // End Collection
    )

    private var btAdapter: BluetoothAdapter? = null
    private var hidDevice: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null       // 연결된 PC(호스트)

    private lateinit var sensorManager: SensorManager
    private var accel: Sensor? = null
    private var gyro: Sensor? = null

    // 화면 요소
    private lateinit var statusText: TextView
    private lateinit var deviceSpinner: Spinner
    private lateinit var modeSpinner: Spinner
    private lateinit var sensSeek: SeekBar

    private var bonded: List<BluetoothDevice> = emptyList()

    // 모드: 0 = 슬라이드(가속도), 1 = 기울기(자이로)
    private var mode = 1
    private var sensitivity = 8f

    // 가속도 적분용 속도 상태
    private var vx = 0f
    private var vy = 0f
    private var lastT = 0L

    private val handler = Handler(Looper.getMainLooper())

    // ---------- UI 구성 ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 48)
        }

        statusText = TextView(this).apply {
            text = "권한 확인 중…"
            textSize = 16f
        }
        root.addView(statusText)

        root.addView(label("연결할 PC 선택 (먼저 폰에서 페어링 필요)"))
        deviceSpinner = Spinner(this)
        root.addView(deviceSpinner)

        val connectBtn = Button(this).apply { text = "연결" }
        root.addView(connectBtn)

        root.addView(label("포인터 모드"))
        modeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("슬라이드 (바닥에 놓고 밀기·가속도)", "기울기 (폰 기울이기·자이로) — 추천")
            )
            setSelection(1)
        }
        root.addView(modeSpinner)

        root.addView(label("감도"))
        sensSeek = SeekBar(this).apply {
            max = 30
            progress = 8
        }
        root.addView(sensSeek)

        // 좌/우 클릭 버튼
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 48, 0, 0)
        }
        val leftBtn = Button(this).apply {
            text = "왼쪽 클릭"
            textSize = 20f
        }
        val rightBtn = Button(this).apply {
            text = "오른쪽 클릭"
            textSize = 20f
        }
        val lp = LinearLayout.LayoutParams(0, 260, 1f).apply { setMargins(8, 0, 8, 0) }
        btnRow.addView(leftBtn, lp)
        btnRow.addView(rightBtn, LinearLayout.LayoutParams(0, 260, 1f).apply { setMargins(8, 0, 8, 0) })
        root.addView(btnRow)

        setContentView(root)

        // 리스너
        connectBtn.setOnClickListener { connectSelected() }
        modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                mode = pos; vx = 0f; vy = 0f
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        sensSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { sensitivity = p.toFloat() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        leftBtn.setOnClickListener { click(0x01) }   // 비트0 = 왼쪽
        rightBtn.setOnClickListener { click(0x02) }  // 비트1 = 오른쪽

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        accel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

        requestPermsAndInit()
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setPadding(0, 40, 0, 8)
    }

    // ---------- 권한 ----------
    private val neededPerms: Array<String>
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else
            arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)

    private fun hasPerms() = neededPerms.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestPermsAndInit() {
        if (hasPerms()) initBluetooth()
        else ActivityCompat.requestPermissions(this, neededPerms, 100)
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        super.onRequestPermissionsResult(rc, p, r)
        if (hasPerms()) initBluetooth() else statusText.text = "블루투스 권한이 필요합니다."
    }

    // ---------- 블루투스 HID 등록 ----------
    private fun initBluetooth() {
        val mgr = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        btAdapter = mgr.adapter
        if (btAdapter?.isEnabled != true) {
            statusText.text = "블루투스를 켜주세요."
            return
        }
        loadBondedDevices()

        btAdapter?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidDevice = proxy as BluetoothHidDevice
                    registerAsMouse()
                }
            }
            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) hidDevice = null
            }
        }, BluetoothProfile.HID_DEVICE)
    }

    private fun registerAsMouse() {
        val sdp = BluetoothHidDeviceAppSdpSettings(
            "PhoneMouse",
            "Nauka 폰 마우스",
            "Nauka",
            BluetoothHidDevice.SUBCLASS1_MOUSE,
            mouseDescriptor
        )
        try {
            hidDevice?.registerApp(sdp, null, null, { it.run() }, hidCallback)
            statusText.text = "마우스로 등록됨. PC를 선택하고 [연결]을 누르세요."
        } catch (e: SecurityException) {
            statusText.text = "권한 오류: ${e.message}"
        }
    }

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            runOnUiThread {
                when (state) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        host = device
                        statusText.text = "연결됨 ✔  포인터를 움직여 보세요."
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> {
                        host = null
                        statusText.text = "연결 끊김. 다시 [연결]을 누르세요."
                    }
                }
            }
        }
    }

    // ---------- 페어링된 기기 목록 ----------
    private fun loadBondedDevices() {
        try {
            bonded = btAdapter?.bondedDevices?.toList() ?: emptyList()
            val names = bonded.map { d ->
                try { d.name ?: d.address } catch (e: SecurityException) { d.address }
            }
            deviceSpinner.adapter = ArrayAdapter(
                this, android.R.layout.simple_spinner_dropdown_item,
                if (names.isEmpty()) listOf("페어링된 기기 없음") else names
            )
        } catch (e: SecurityException) {
            statusText.text = "권한 오류로 기기 목록을 못 읽음"
        }
    }

    private fun connectSelected() {
        val pos = deviceSpinner.selectedItemPosition
        if (bonded.isEmpty() || pos < 0 || pos >= bonded.size) {
            Toast.makeText(this, "먼저 폰 설정에서 PC와 페어링하세요.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            hidDevice?.connect(bonded[pos])
            statusText.text = "연결 시도 중…"
        } catch (e: SecurityException) {
            statusText.text = "연결 권한 오류"
        }
    }

    // ---------- 리포트 전송 ----------
    private fun sendMouse(buttons: Int, dx: Int, dy: Int, wheel: Int) {
        val h = host ?: return
        val d = hidDevice ?: return
        val report = byteArrayOf(
            buttons.toByte(),
            dx.coerceIn(-127, 127).toByte(),
            dy.coerceIn(-127, 127).toByte(),
            wheel.coerceIn(-127, 127).toByte()
        )
        try { d.sendReport(h, 0, report) } catch (e: SecurityException) { /* 무시 */ }
    }

    private fun click(button: Int) {
        sendMouse(button, 0, 0, 0)                       // 누름
        handler.postDelayed({ sendMouse(0, 0, 0, 0) }, 30) // 뗌
    }

    // ---------- 센서 → 포인터 이동 ----------
    override fun onResume() {
        super.onResume()
        accel?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        gyro?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (host == null) return

        if (mode == 1 && e.sensor.type == Sensor.TYPE_GYROSCOPE) {
            // 기울기 모드: 회전 각속도(rad/s)를 그대로 이동량에 매핑
            // 폰을 좌우로 돌리면 x, 앞뒤로 기울이면 y
            val g = sensitivity * 2.2f
            val dx = (-e.values[1] * g).toInt()
            val dy = (-e.values[0] * g).toInt()
            if (abs(dx) > 0 || abs(dy) > 0) sendMouse(0, dx, dy, 0)

        } else if (mode == 0 && e.sensor.type == Sensor.TYPE_LINEAR_ACCELERATION) {
            // 슬라이드 모드: 중력 제외 가속도를 적분해 속도 → 이동량
            val now = System.nanoTime()
            if (lastT == 0L) { lastT = now; return }
            val dt = (now - lastT) / 1_000_000_000f
            lastT = now

            val dead = 0.06f
            var ax = e.values[0]; var ay = e.values[1]
            if (abs(ax) < dead) ax = 0f
            if (abs(ay) < dead) ay = 0f

            vx = vx * 0.85f + ax * dt   // 감쇠 적분(드리프트 억제)
            vy = vy * 0.85f + ay * dt

            val g = sensitivity * 90f
            val dx = (vx * g).toInt()
            val dy = (-vy * g).toInt()
            if (abs(dx) > 0 || abs(dy) > 0) sendMouse(0, dx, dy, 0)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDestroy() {
        super.onDestroy()
        try {
            host?.let { hidDevice?.disconnect(it) }
            hidDevice?.unregisterApp()
        } catch (e: SecurityException) { /* 무시 */ }
    }
}
