package com.sshclient.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 添加 / 编辑服务器表单。
 */
public class EditServerActivity extends Activity {

    public static final String EXTRA_SERVER_ID = "server_id";

    private static final int REQUEST_PICK_KEY = 1;
    private static final int MAX_KEY_BYTES = 1024 * 1024;

    private ServerStore store;
    private ServerProfile editing;

    private TextView titleView;
    private EditText nameInput;
    private EditText hostInput;
    private EditText portInput;
    private EditText userInput;
    private Spinner authSpinner;
    private LinearLayout keyGroup;
    private LinearLayout passwordGroup;
    private EditText keyInput;
    private EditText passphraseInput;
    private EditText passwordInput;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_edit);

        store = new ServerStore(this);
        titleView = (TextView) findViewById(R.id.edit_title);
        nameInput = (EditText) findViewById(R.id.name_input);
        hostInput = (EditText) findViewById(R.id.host_input);
        portInput = (EditText) findViewById(R.id.port_input);
        userInput = (EditText) findViewById(R.id.user_input);
        authSpinner = (Spinner) findViewById(R.id.auth_spinner);
        keyGroup = (LinearLayout) findViewById(R.id.key_group);
        passwordGroup = (LinearLayout) findViewById(R.id.password_group);
        keyInput = (EditText) findViewById(R.id.key_input);
        passphraseInput = (EditText) findViewById(R.id.passphrase_input);
        passwordInput = (EditText) findViewById(R.id.password_input);

        ArrayAdapter<String> authAdapter = new ArrayAdapter<String>(
                this,
                android.R.layout.simple_spinner_item,
                getResources().getStringArray(R.array.auth_type_labels));
        authAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        authSpinner.setAdapter(authAdapter);
        authSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateAuthVisibility(position == 0);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                updateAuthVisibility(true);
            }
        });

        long id = getIntent().getLongExtra(EXTRA_SERVER_ID, 0);
        if (id > 0) {
            editing = store.get(id);
        }
        if (editing != null) {
            titleView.setText(R.string.edit_server_title);
            nameInput.setText(editing.name);
            hostInput.setText(editing.host);
            portInput.setText(String.valueOf(editing.port));
            userInput.setText(editing.user);
            authSpinner.setSelection("key".equals(editing.authType) ? 0 : 1);
            keyInput.setText(editing.privateKey);
            passphraseInput.setText(editing.passphrase);
            passwordInput.setText(editing.password);
        } else {
            editing = new ServerProfile();
            titleView.setText(R.string.add_server_title);
            portInput.setText(String.valueOf(editing.port));
        }

        Button importButton = (Button) findViewById(R.id.import_key_button);
        importButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickKeyFile();
            }
        });

        Button saveButton = (Button) findViewById(R.id.save_button);
        saveButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                save();
            }
        });
    }

    private void updateAuthVisibility(boolean useKey) {
        keyGroup.setVisibility(useKey ? View.VISIBLE : View.GONE);
        passwordGroup.setVisibility(useKey ? View.GONE : View.VISIBLE);
    }

    private void pickKeyFile() {
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.setType("*/*");
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        try {
            startActivityForResult(intent, REQUEST_PICK_KEY);
        } catch (Exception e) {
            Toast.makeText(this, R.string.import_key_failed, Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_KEY || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        InputStream input = null;
        try {
            input = getContentResolver().openInputStream(uri);
            if (input == null) {
                throw new IllegalStateException("无法打开所选文件");
            }
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            int total = 0;
            while ((count = input.read(buffer)) > 0) {
                output.write(buffer, 0, count);
                total += count;
                if (total > MAX_KEY_BYTES) {
                    break;
                }
            }
            keyInput.setText(output.toString("UTF-8"));
            authSpinner.setSelection(0);
        } catch (Exception e) {
            Toast.makeText(this, R.string.import_key_failed, Toast.LENGTH_SHORT).show();
        } finally {
            if (input != null) {
                try {
                    input.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void save() {
        String name = nameInput.getText().toString().trim();
        String host = hostInput.getText().toString().trim();
        String portText = portInput.getText().toString().trim();
        String user = userInput.getText().toString().trim();
        boolean useKey = authSpinner.getSelectedItemPosition() == 0;
        String key = keyInput.getText().toString().trim();
        String passphrase = passphraseInput.getText().toString();
        String password = passwordInput.getText().toString();

        if (name.isEmpty()) {
            nameInput.setError(getString(R.string.error_name_required));
            nameInput.requestFocus();
            return;
        }
        if (host.isEmpty()) {
            hostInput.setError(getString(R.string.error_host_required));
            hostInput.requestFocus();
            return;
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            port = -1;
        }
        if (port < 1 || port > 65535) {
            portInput.setError(getString(R.string.error_port_invalid));
            portInput.requestFocus();
            return;
        }
        if (user.isEmpty()) {
            userInput.setError(getString(R.string.error_user_required));
            userInput.requestFocus();
            return;
        }
        if (useKey && key.isEmpty()) {
            keyInput.setError(getString(R.string.error_key_required));
            keyInput.requestFocus();
            return;
        }
        if (!useKey && password.isEmpty()) {
            passwordInput.setError(getString(R.string.error_password_required));
            passwordInput.requestFocus();
            return;
        }

        editing.name = name;
        editing.host = host;
        editing.port = port;
        editing.user = user;
        editing.authType = useKey ? "key" : "password";
        editing.privateKey = useKey ? key : "";
        editing.passphrase = useKey ? passphrase : "";
        editing.password = useKey ? "" : password;

        store.save(editing);
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
        setResult(RESULT_OK);
        finish();
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right);
    }
}
