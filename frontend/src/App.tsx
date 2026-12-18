import { GameArena } from './components/GameArena';
import { LobbyBrowser } from './components/LobbyBrowser';
import { NicknameScreen } from './components/NicknameScreen';
import { WaitingRoom } from './components/WaitingRoom';
import { useGameSocket } from './hooks/useGameSocket';

export default function App() {
  const {
    session,
    connectionState,
    publicRooms,
    room,
    errorMsg,
    clearError,
    registerNickname,
    switchNickname,
    registerTerrainListeners,
    refreshRooms,
    createRoom,
    createSolo,
    joinRoom,
    leaveRoom,
    toggleReady,
    switchTeam,
    updateConfig,
    addBot,
    removeBot,
    startMatch,
    returnToLobby,
    rematch,
    sendMove,
    sendAim,
    sendWeapon,
    sendFire,
  } = useGameSocket();

  if (!session) {
    return (
      <NicknameScreen
        onSubmit={registerNickname}
        errorMsg={errorMsg}
        onClearError={clearError}
      />
    );
  }

  if (room && room.status !== 'LOBBY' && room.match) {
    return (
      <GameArena
        room={room}
        myPlayerId={session.playerId}
        registerTerrainListeners={registerTerrainListeners}
        onMove={sendMove}
        onAim={sendAim}
        onSelectWeapon={sendWeapon}
        onFire={sendFire}
        onLeaveRoom={leaveRoom}
        onRematch={rematch}
        onReturnToLobby={returnToLobby}
      />
    );
  }

  if (room && room.status === 'LOBBY') {
    return (
      <WaitingRoom
        room={room}
        myPlayerId={session.playerId}
        errorMsg={errorMsg}
        onClearError={clearError}
        onLeave={leaveRoom}
        onToggleReady={toggleReady}
        onSwitchTeam={switchTeam}
        onUpdateConfig={updateConfig}
        onAddBot={addBot}
        onRemoveBot={removeBot}
        onStartMatch={startMatch}
      />
    );
  }

  return (
    <LobbyBrowser
      nickname={session.nickname}
      connectionState={connectionState}
      publicRooms={publicRooms}
      errorMsg={errorMsg}
      onClearError={clearError}
      onSwitchNickname={switchNickname}
      onRefreshRooms={refreshRooms}
      onJoinRoom={joinRoom}
      onCreateRoom={createRoom}
      onCreateSolo={createSolo}
    />
  );
}
