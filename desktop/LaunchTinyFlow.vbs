Set WshShell = CreateObject("WScript.Shell")
WshShell.CurrentDirectory = "d:\apps\TinyFlow\desktop"
WshShell.Run """d:\apps\TinyFlow\desktop\node_modules\electron\dist\electron.exe"" . --no-sandbox", 0, False
